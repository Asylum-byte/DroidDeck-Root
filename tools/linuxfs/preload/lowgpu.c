/* SPDX-License-Identifier: GPL-3.0-or-later
 *
 * DD_LOW_GPU_MAPS=1: in a 32-bit Windows program, GPU memory is mapped below 4 GB.
 *
 * Android's PowerVR driver lets the kernel choose where a buffer goes and has no
 * VK_EXT_map_memory_placed, so Wine gets a pointer a 32-bit program cannot hold and
 * answers VK_ERROR_OUT_OF_HOST_MEMORY. Nothing mapped is ever replaced.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <unistd.h>

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

#define LG_LOW 0x10000000ul
#define LG_HIGH 0xffff0000ul
#define LG_DRM_MAJOR 226

typedef void *(*lg_mmap_fn)(void *, size_t, int, int, int, off_t);
typedef int (*lg_line_fn)(const char *line, void *arg);

static _Atomic uintptr_t lg_next = LG_LOW;
static _Atomic int lg_state;

/* Lines go to fn until it returns nonzero; no allocation, since the driver maps under its own locks. */
static int lg_maps(lg_line_fn fn, void *arg) {
  char buf[4096];
  size_t used = 0;
  int r = 0, fd = (int)syscall(SYS_openat, AT_FDCWD, "/proc/self/maps", O_RDONLY | O_CLOEXEC, 0);
  if (fd < 0) return 0;
  for (;;) {
    char *line = buf, *end;
    ssize_t n = syscall(SYS_read, fd, buf + used, sizeof(buf) - 1 - used);
    if (n < 0 && errno == EINTR) continue;
    if (n <= 0) break;
    used += (size_t)n;
    buf[used] = 0;
    while ((end = strchr(line, '\n'))) {
      *end = 0;
      if ((r = fn(line, arg))) goto done;
      line = end + 1;
    }
    used = (size_t)(buf + used - line);
    if (used == sizeof(buf) - 1) used = 0;
    memmove(buf, line, used);
  }
done:
  syscall(SYS_close, fd);
  return r;
}

static int lg_is_wow64(const char *line, void *arg) {
  (void)arg;
  return strstr(line, "/i386-windows/ntdll.dll") || strstr(line, "/wow64.dll");
}

static int lg_on(void) {
  int state = lg_state;
  if (!state) {
    const char *value = getenv("DD_LOW_GPU_MAPS");
    state = value && !strcmp(value, "1") && lg_maps(lg_is_wow64, NULL) ? 1 : -1;
    lg_state = state;
  }
  return state > 0;
}

struct lg_gap {
  uintptr_t from, size, found;
};

static int lg_find_gap(const char *line, void *arg) {
  struct lg_gap *gap = arg;
  uintptr_t first, last;
  if (sscanf(line, "%" SCNxPTR "-%" SCNxPTR, &first, &last) != 2) return 0;
  if (first > LG_HIGH) first = LG_HIGH;
  if (first > gap->from && first - gap->from >= gap->size) {
    gap->found = gap->from;
    return 1;
  }
  if (last > gap->from) gap->from = last;
  return gap->from >= LG_HIGH;
}

static void *lg_try(lg_mmap_fn real, uintptr_t at, size_t len, int prot, int flags, int fd, off_t off) {
  void *p = real((void *)at, len, prot, flags | MAP_FIXED_NOREPLACE, fd, off);
  if (p == MAP_FAILED || (uintptr_t)p == at) return p;
  syscall(SYS_munmap, p, len);
  errno = EEXIST;
  return MAP_FAILED;
}

int dd_low_gpu_mmap(void *addr, size_t len, int prot, int flags, int fd, off_t off, lg_mmap_fn real, void **out)
    __attribute__((visibility("hidden")));
int dd_low_gpu_mmap(void *addr, size_t len, int prot, int flags, int fd, off_t off, lg_mmap_fn real, void **out) {
  uintptr_t page = (uintptr_t)sysconf(_SC_PAGESIZE), size = (len + page - 1) & ~(page - 1), at;
  struct stat st;
  int saved = errno, pass;
  void *p;
  if (__builtin_expect(lg_state < 0, 1)) return 0;
  if (addr || fd < 0 || !len || size > LG_HIGH - LG_LOW || (prot & PROT_EXEC) || (flags & MAP_TYPE) != MAP_SHARED ||
      (flags & (MAP_ANONYMOUS | MAP_FIXED | MAP_FIXED_NOREPLACE)))
    return 0;
  if (fstat(fd, &st) || !S_ISCHR(st.st_mode) || major(st.st_rdev) != LG_DRM_MAJOR || !lg_on()) {
    errno = saved;
    return 0;
  }
  at = __atomic_fetch_add((uintptr_t *)&lg_next, size, __ATOMIC_RELAXED);
  if (at >= LG_LOW && at < LG_HIGH && size <= LG_HIGH - at) {
    p = lg_try(real, at, len, prot, flags, fd, off);
    if (p != MAP_FAILED) goto mapped;
    if (errno != EEXIST && errno != ENOMEM) return 0;
  }
  for (pass = 0; pass < 8; pass++) {
    struct lg_gap gap = {LG_LOW, size, 0};
    if (!lg_maps(lg_find_gap, &gap)) gap.found = gap.from < LG_HIGH && size <= LG_HIGH - gap.from ? gap.from : 0;
    if (!gap.found) break;
    p = lg_try(real, gap.found, len, prot, flags, fd, off);
    if (p != MAP_FAILED) {
      lg_next = gap.found + size;
      goto mapped;
    }
    if (errno != EEXIST && errno != ENOMEM) break;
  }
  /* No room left: the driver's own address still serves memory the program never maps itself. */
  errno = saved;
  return 0;
mapped:
  errno = saved;
  *out = p;
  return 1;
}
