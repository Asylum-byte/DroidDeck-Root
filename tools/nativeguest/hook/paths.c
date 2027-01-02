// Part of libddnatv-hook.so, included by ddnatv-hook.c (one translation unit, so the
// parts share their static functions and are built with the same command as before).
//
// Path translation: Ubuntu paths (/usr, /etc, ...) mapped into the rootfs, Android's own mounts
// left alone, and the library directories of the rootfs.

#include "../root_alias.h"

// ---- Path translation -------------------------------------------------------------------
// Pure string functions (no syscalls), so tests/native can check them directly. They run on
// every file-system call, so they avoid snprintf and compute the rootfs prefix length once.

static char g_ddnatv_root[PATH_MAX] = {0};
static size_t g_ddnatv_root_len = 0;

// The path the kernel reports for [path] (/proc/self/fd, getcwd(), realpath()): for a targetSdk 30+
// app, Android's own /data/user/0 is a link to /data/data, so the app's paths are not what the kernel
// gives back for them. Into out, or path itself when it cannot be resolved; returns out's length.
static char *(*libc_realpath)(const char *, char *) = NULL;
static long (*libc_syscall)(long, ...) = NULL;

static void ddnatv_resolve_libc(void) {
    if (!libc_realpath) libc_realpath = (char *(*)(const char *, char *))dlsym(RTLD_NEXT, "realpath");
    if (!libc_syscall) libc_syscall = (long (*)(long, ...))dlsym(RTLD_NEXT, "syscall");
}

// libc's, not the program's: bash has a setenv of its own, and once that has run before main its getenv
// no longer reads the environment, in any library that starts after this one.
static void ddnatv_setenv(const char *name, const char *value, int overwrite) {
    static int (*libc_setenv)(const char *, const char *, int) = NULL;
    if (!libc_setenv) libc_setenv = (int (*)(const char *, const char *, int))dlsym(RTLD_NEXT, "setenv");
    if (libc_setenv) libc_setenv(name, value, overwrite);
}

// Where [given] really is, asked of the kernel with one walk of the path: 1, or 0 when it has no such answer.
static int ddnatv_kernel_realpath(const char *given, char resolved[PATH_MAX]) {
    ddnatv_resolve_libc();
    if (!libc_syscall || given[0] != '/' || strncmp(given, "/proc/", 6) == 0) return 0;
    int fd = (int)libc_syscall(SYS_openat, AT_FDCWD, given, O_PATH | O_CLOEXEC);
    if (fd < 0) return 0;
    char link[32];
    snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
    ssize_t n = libc_syscall(SYS_readlinkat, AT_FDCWD, link, resolved, PATH_MAX - 1);
    libc_syscall(SYS_close, fd);
    if (n <= 0 || n >= PATH_MAX - 1 || resolved[0] != '/') return 0;
    resolved[n] = '\0';
    return 1;
}

static size_t ddnatv_resolve_path(const char *path, size_t len, char *out, size_t outsz, int *found) {
    char given[PATH_MAX];
    if (len >= sizeof(given)) len = sizeof(given) - 1;
    memcpy(given, path, len);
    given[len] = '\0';
    char resolved[PATH_MAX];
    const char *use = ddnatv_kernel_realpath(given, resolved) ? resolved : given;
    if (use == given && libc_realpath && libc_realpath(given, resolved)) use = resolved;
    if (found) *found = use != given;
    size_t n = strlen(use);
    if (n >= outsz) n = outsz - 1;
    memcpy(out, use, n);
    out[n] = '\0';
    return n;
}

static size_t ddnatv_kernel_path(const char *path, size_t len, char *out, size_t outsz) {
    return ddnatv_resolve_path(path, len, out, outsz, NULL);
}

static void ddnatv_set_root(const char *root, size_t len) {
    if (!root) len = 0;
    if (len > 0) len = ddnatv_kernel_path(root, len, g_ddnatv_root, sizeof(g_ddnatv_root));
    g_ddnatv_root[len] = '\0';
    g_ddnatv_root_len = len;
}

// Mounts that proot used to provide: "src:dst" pairs from DDNATV_BINDS ('|' separated), longest dst first.
// A path under dst is read from src; src equal to dst keeps a host path that would otherwise be
// looked up in the rootfs.
struct ddnatv_bind {
    char *src, *dst;
    size_t src_len, dst_len;
    int identity;
    int links;
    size_t card_len;
    int resolved;
    int order; // position in DDNATV_BINDS: the earlier of two mounts of one folder is its guest path
};
// as many as the session has: a fixed table dropped what came after its 128th entry
static struct ddnatv_bind *g_binds = NULL;
static int g_nbinds = 0;
static const struct ddnatv_bind *g_card_programs = NULL;
static const struct ddnatv_bind *g_card_any = NULL; // the same or the one of Proton
static size_t g_card_files_len = 0;                 // how much of its source is the app's folder of the card
static char *g_binds_raw = NULL;
static char *g_binds_kernel = NULL;
// The phone's internal storage is mounted at its own path only when the user lets Linux see it
static int g_shared_storage_hidden = 0;

// /storage/emulated/<user>, where the session mounts the whole of it
static int is_internal_storage_root(const char *dst, size_t len) {
    if (len <= 18 || strncmp(dst, "/storage/emulated/", 18) != 0) return 0;
    for (size_t i = 18; i < len; i++)
        if (dst[i] < '0' || dst[i] > '9') return 0;
    return 1;
}

// Whether path is prefix or below it, however its parts are separated ("/storage//./emulated");
// the kernel resolves every spelling to the same folder.
static int is_loose_path_prefix(const char *path, const char *prefix) {
    while (*prefix) {
        if (*prefix == '/') {
            if (*path != '/') return 0;
            for (;;) {
                while (*path == '/') path++;
                if (path[0] == '.' && (path[1] == '/' || path[1] == '\0')) path++;
                else break;
            }
            prefix++;
        } else if (*path++ != *prefix++) {
            return 0;
        }
    }
    return *path == '/' || *path == '\0';
}

static int is_internal_storage_path(const char *path) {
    return is_loose_path_prefix(path, "/sdcard") || is_loose_path_prefix(path, "/storage/emulated") ||
           is_loose_path_prefix(path, "/storage/self");
}
// The session's host name (DDNATV_HOSTNAME), what proot put in uname(): Android's kernel says "localhost"
static char g_hostname[65];
// A Flatpak sandbox's: the session's rootfs (DDNATV_LINK_ROOT), whose hook stored absolute guest
// link targets as paths in it, as the kernel follows them there; in the sandbox they are guest paths
static char g_link_root[PATH_MAX];
static size_t g_link_root_len = 0;
static char g_mount_table[PATH_MAX] = "/proc/self/mountinfo";

static int ddnatv_bind_longer_first(const void *a, const void *b) {
    const struct ddnatv_bind *x = a, *y = b;
    return (y->dst_len > x->dst_len) - (y->dst_len < x->dst_len);
}

static size_t ddnatv_append(char *out, size_t outsz, size_t used, const char *s, size_t len);

static uint64_t ddnatv_hash(const char *s) {
    uint64_t h = 1469598103934665603ULL;
    for (; *s; s++) {
        h ^= (unsigned char)*s;
        h *= 1099511628211ULL;
    }
    return h;
}

static const struct ddnatv_bind *card_folder(const char *folder) {
    size_t len = strlen(folder);
    for (int i = 0; i < g_nbinds; i++) {
        const struct ddnatv_bind *b = &g_binds[i];
        if (b->src_len > len && strcmp(b->src + b->src_len - len, folder) == 0 && strstr(b->src, "/Android/data/")) return b;
    }
    return NULL;
}

static void ddnatv_load_binds(const char *spec, const char *known) {
    if (!spec || !spec[0]) return;
    char *raw = strdup(spec);
    char *copy = strdup(spec);
    if (!raw || !copy) { free(raw); free(copy); return; }
    char *save = NULL;
    size_t count = 1;
    for (const char *c = spec; *c; c++) count += *c == '|';
    struct ddnatv_bind *binds = calloc(count, sizeof(*binds));
    int n = 0;
    const char **given = calloc(count, sizeof(*given));
    if (!binds || !given) { free(binds); free(given); free(raw); free(copy); return; }
    char hash[17];
    snprintf(hash, sizeof(hash), "%016llx", (unsigned long long)ddnatv_hash(spec));
    char *cache = known && strncmp(known, hash, 16) == 0 && known[16] == '|' ? strdup(known + 17) : NULL;
    char *next = cache;
    for (char *entry = strtok_r(copy, "|", &save); entry && (size_t)n < count; entry = strtok_r(NULL, "|", &save)) {
        char *colon = strchr(entry, ':');
        const char *src = entry;
        const char *dst = colon ? colon + 1 : entry;
        if (colon) *colon = '\0';
        if (src[0] != '/' || dst[0] != '/' || strcmp(dst, "/") == 0) continue;
        char *cached = next;
        if (next) {
            char *bar = strchr(next, '|');
            if (bar) *bar = '\0';
            next = bar ? bar + 1 : NULL;
        }
        int index = n++;
        struct ddnatv_bind *b = &binds[index];
        given[index] = src;
        char kernel_src[PATH_MAX];
        if (strcmp(src, dst) != 0) {
            if (cached && cached[0] == '/') {
                src = cached;
                b->resolved = 1;
            } else {
                for (int j = 0; j < index && !b->resolved; j++) {
                    if (binds[j].resolved && strcmp(given[j], src) == 0) {
                        src = binds[j].src;
                        b->resolved = 1;
                    }
                }
                if (!b->resolved) {
                    ddnatv_resolve_path(src, strlen(src), kernel_src, sizeof(kernel_src), &b->resolved);
                    const char *lead = src;
                    while (lead[0] == '/' && lead[1] == '/') lead++;
                    if (strncmp(lead, "/proc/", 6) == 0 || strchr(kernel_src, '|')) b->resolved = 0;
                    if (strncmp(kernel_src, "/proc/", 6) != 0 || kernel_src[6] < '0' || kernel_src[6] > '9') src = kernel_src;
                }
            }
        }
        b->src = strdup(src);
        b->dst = strdup(dst);
        if (!b->src || !b->dst) {
            for (int i = 0; i < n; i++) { free(binds[i].src); free(binds[i].dst); }
            free(binds); free(given); free(cache); free(raw); free(copy);
            return;
        }
        b->src_len = strlen(src);
        b->dst_len = strlen(dst);
        while (b->dst_len > 1 && b->dst[b->dst_len - 1] == '/') b->dst[--b->dst_len] = '\0';
        while (b->src_len > 1 && b->src[b->src_len - 1] == '/') b->src[--b->src_len] = '\0';
        b->identity = strcmp(b->src, b->dst) == 0;
        b->order = index;
    }
    size_t size = 17;
    for (int i = 0; i < n; i++) size += 1 + (binds[i].resolved ? binds[i].src_len : 0);
    long page = sysconf(_SC_PAGESIZE);
    char *table = size + 21 <= (size_t)(page > 0 ? page : 4096) * 32 ? malloc(size + 1) : NULL;
    if (table) {
        size_t used = ddnatv_append(table, size + 1, 0, hash, 16);
        for (int i = 0; i < n; i++) {
            used = ddnatv_append(table, size + 1, used, "|", 1);
            if (binds[i].resolved) used = ddnatv_append(table, size + 1, used, binds[i].src, binds[i].src_len);
        }
        if (!known || strcmp(known, table) != 0) ddnatv_setenv("DDNATV_BINDS_KERNEL", table, 1);
        g_binds_kernel = table;
    }
    free(cache);
    free(given);
    free(copy);
    qsort(binds, (size_t)n, sizeof(binds[0]), ddnatv_bind_longer_first);
    g_binds = binds;
    g_nbinds = n;
    g_card_programs = card_folder("/files/programs");
    g_card_any = g_card_programs ? g_card_programs : card_folder("/files/proton");
    if (g_card_any) g_card_files_len = (size_t)(strrchr(g_card_any->src, '/') - g_card_any->src);
    g_binds_raw = raw;
    g_shared_storage_hidden = g_nbinds > 0;
    for (int i = 0; i < g_nbinds; i++)
        if (g_binds[i].identity && is_internal_storage_root(g_binds[i].dst, g_binds[i].dst_len)) g_shared_storage_hidden = 0;
}

// Appends s[0..len) to out[0..used) and NUL-terminates, truncating like snprintf.
// Returns the new length.
static size_t ddnatv_append(char *out, size_t outsz, size_t used, const char *s, size_t len) {
    if (outsz == 0) return 0;
    size_t room = used < outsz - 1 ? outsz - 1 - used : 0;
    if (len > room) len = room;
    if (len > 0) memcpy(out + used, s, len);
    out[used + len] = '\0';
    return used + len;
}

// Copies the string src into out[0..outsz), truncated and NUL-terminated as strncpy() followed by
// out[outsz - 1] = '\0' leaves it, but writes only the bytes of the string: strncpy() fills the rest
// of a PATH_MAX buffer with zeros, 4 KB of writes for a path of 30 characters, and in a child that a
// shell has just forked every page written is a copy-on-write fault.
static size_t ddnatv_copy_cstr(char *out, size_t outsz, const char *src) {
    if (outsz == 0) return 0;
    size_t len = strnlen(src, outsz - 1);
    memcpy(out, src, len);
    out[len] = '\0';
    return len;
}

static inline int is_path_prefix(const char *path, const char *prefix, size_t prefix_len) {
    if (strncmp(path, prefix, prefix_len) != 0) return 0;
    return path[prefix_len] == '/' || path[prefix_len] == '\0';
}

static inline const char *get_rootfs_subpath(const char *target) {
    if (!target || g_ddnatv_root_len == 0) return NULL;
    if (strncmp(target, g_ddnatv_root, g_ddnatv_root_len) == 0 &&
        (target[g_ddnatv_root_len] == '/' || target[g_ddnatv_root_len] == '\0')) {
        return target + g_ddnatv_root_len;
    }
    return NULL;
}

// A guest path that a session mount puts outside the rootfs (/run/droiddeck, a game library): a
// program or script there is the guest's, and a script's "#!/bin/sh" is the rootfs shell. The
// kernel ran them with Android's /system/bin/sh, which found no /usr/bin/kwin_wayland.
static int is_mapped_guest_path(const char *path) {
    if (!path || path[0] != '/') return 0;
    for (int i = 0; i < g_nbinds; i++) {
        const struct ddnatv_bind *b = &g_binds[i];
        if (b->identity) continue;
        if (is_path_prefix(path, b->dst, b->dst_len)) return 1;
        // its real place too: a relative program is made absolute from the real working directory
        if (is_path_prefix(path, b->src, b->src_len) && get_rootfs_subpath(b->src) == NULL) return 1;
    }
    return 0;
}

static int is_identity_bound_path(const char *path) {
    if (!path || path[0] != '/') return 0;
    for (int i = 0; i < g_nbinds; i++)
        if (g_binds[i].identity && is_path_prefix(path, g_binds[i].dst, g_binds[i].dst_len)) return 1;
    return 0;
}

// Android's own mounts and files, which must never be redirected into the rootfs.
// `path` starts with '/'; a prefix can only match when its second character does.
static int is_android_host_path_in(const char *path, int storage_hidden) {
    switch (path[1]) {
    case 'a': return is_path_prefix(path, "/apex", 5);
    case 'c': return is_path_prefix(path, "/config", 7);
    case 'd': return is_path_prefix(path, "/dev", 4) || is_path_prefix(path, "/d", 2) ||
                     is_path_prefix(path, "/data", 5);
    case 'l': return is_path_prefix(path, "/linkerconfig", 13);
    case 'o': return is_path_prefix(path, "/odm", 4) || is_path_prefix(path, "/oem", 4);
    case 'p': return is_path_prefix(path, "/proc", 5) || is_path_prefix(path, "/product", 8);
    case 's': if (storage_hidden && is_internal_storage_path(path)) return 0;
              return strcmp(path, "/sbin/su") == 0 || strcmp(path, "/su") == 0 ||
                     is_path_prefix(path, "/sys", 4) || is_path_prefix(path, "/system", 7) ||
                     is_path_prefix(path, "/system_ext", 11) || is_path_prefix(path, "/sdcard", 7) ||
                     is_path_prefix(path, "/storage", 8);
    case 'v': return is_path_prefix(path, "/vendor", 7);
    default:  return 0;
    }
}

static int is_android_host_path(const char *path) {
    return is_android_host_path_in(path, g_shared_storage_hidden);
}

static const char *rewrite_path_in_root(const char *path, char *buffer, size_t bufsize);
#ifndef DDNATV_HOST_TEST
static const char *proc_root_host(const char *path, char *buf, size_t size, int bare, int follow);
static const char *rewrite_path_follow(const char *path, char *buffer, size_t bufsize);
static const char *proc_root_at(int dirfd, const char *rel, char *buf, size_t size);
#endif

#if defined(__aarch64__)
static long raw_readlinkat(int dirfd, const char *path, char *buf, size_t size) {
    register long x8 __asm__("x8") = 78; // readlinkat, made directly: the hook's own readlink would map the path again
    register long x0 __asm__("x0") = dirfd;
    register long x1 __asm__("x1") = (long)path;
    register long x2 __asm__("x2") = (long)buf;
    register long x3 __asm__("x3") = (long)size;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory");
    return x0;
}
#endif

static __thread int t_bind_link_depth = 0;

static void normalize_path(char *path);

static int climbs_past_root(const char *dir, const char *target) {
    long depth = 0;
    for (const char *p = dir; *p; p++)
        if (*p != '/' && (p == dir || p[-1] == '/')) depth++;
    for (const char *p = target; *p;) {
        while (*p == '/') p++;
        const char *end = p;
        while (*end && *end != '/') end++;
        size_t len = (size_t)(end - p);
        if (len == 2 && p[0] == '.' && p[1] == '.') {
            if (--depth < 0) return 1;
        } else if (len > 0 && !(len == 1 && p[0] == '.')) {
            depth++;
        }
        p = end;
    }
    return 0;
}

#if defined(__aarch64__)
static long raw_link_dir(const char *link, char *out, size_t size) {
    const char *slash = strrchr(link, '/');
    if (!slash || (size_t)(slash - link) >= PATH_MAX) return -1;
    char dir[PATH_MAX];
    size_t dlen = slash == link ? 1 : (size_t)(slash - link);
    memcpy(dir, link, dlen);
    dir[dlen] = '\0';
    register long x8 __asm__("x8") = 56;
    register long x0 __asm__("x0") = AT_FDCWD;
    register long x1 __asm__("x1") = (long)dir;
    register long x2 __asm__("x2") = O_PATH | O_DIRECTORY | O_CLOEXEC;
    register long x3 __asm__("x3") = 0;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory");
    long fd = x0;
    if (fd < 0) return fd;
    char proc[32];
    snprintf(proc, sizeof(proc), "/proc/self/fd/%ld", fd);
    long n = raw_readlinkat(AT_FDCWD, proc, out, size - 1);
    register long c8 __asm__("x8") = 57;
    register long c0 __asm__("x0") = fd;
    __asm__ volatile("svc #0" : "+r"(c0) : "r"(c8) : "memory");
    if (n < 0) return n;
    if (n == 0 || out[0] != '/') return -1;
    out[n] = '\0';
    return n;
}

static size_t guest_path_of_mount_source(char *buf, size_t len, size_t cap, int *converted);

static const char *guest_path_of_host_dir(const char *dir, char *out, size_t size) {
    const char *sub = get_rootfs_subpath(dir);
    if (sub) {
        ddnatv_copy_cstr(out, size, sub[0] ? sub : "/");
        return out;
    }
    if (dir[0] != '/') return NULL;
    size_t len = ddnatv_copy_cstr(out, size, dir);
    int converted = 0;
    guest_path_of_mount_source(out, len, size, &converted);
    if (converted) return out;
    for (int i = 0; i < g_nbinds; i++) {
        const struct ddnatv_bind *b = &g_binds[i];
        if (b->identity && is_path_prefix(dir, b->dst, b->dst_len)) {
            ddnatv_copy_cstr(out, size, dir);
            return out;
        }
    }
    return NULL;
}

__attribute__((visibility("default"))) const char *ddnatv_guest_path(const char *host, char *out, size_t size) {
    if (!host || !out || size == 0 || strlen(host) >= size) return NULL;
    return guest_path_of_host_dir(host, out, size);
}

static int join_into_bind(const char *dir, const char *target, const char *rest, char *out, size_t size) {
    char guest_dir_buf[PATH_MAX];
    const char *guest_dir = guest_path_of_host_dir(dir, guest_dir_buf, sizeof(guest_dir_buf));
    if (!guest_dir) return 0;
    char joined[PATH_MAX];
    size_t used = ddnatv_append(joined, sizeof(joined), 0, guest_dir, strlen(guest_dir));
    used = ddnatv_append(joined, sizeof(joined), used, "/", 1);
    used = ddnatv_append(joined, sizeof(joined), used, target, strlen(target));
    if (used + 1 >= sizeof(joined)) return 0;
    normalize_path(joined);
    used = ddnatv_append(out, size, 0, joined, strlen(joined));
    if (used + 1 >= size) return 0;
    if (rest[0] == '/' && used > 0 && out[used - 1] == '/') rest++;
    size_t rest_len = strlen(rest);
    if (used + rest_len + 1 >= size) return 0;
    ddnatv_append(out, size, used, rest, rest_len);
    return out[0] == '/';
}

static int relative_link_into_bind(const char *link, const char *target, const char *rest, char *out, size_t size) {
    char dir[PATH_MAX];
    if (raw_link_dir(link, dir, sizeof(dir)) >= 0) return join_into_bind(dir, target, rest, out, size);
    const char *slash = strrchr(link, '/');
    if (!slash) return 0;
    size_t dlen = (size_t)(slash - link);
    memcpy(dir, link, dlen);
    dir[dlen] = '\0';
    return join_into_bind(dir, target, rest, out, size);
}
#endif

// A mount stand-in can hold symbolic links with absolute guest targets (/sys/class/hidraw/hidraw16 ->
// /sys/devices/droiddeck/...): proot follows them inside the guest, the kernel on Android's own /sys.
// A link met on the way to a deeper path is replaced by its target, mapped again; the last component is
// left as it is (lstat() and readlink() must see the link).
#if defined(__aarch64__)
static long raw_open_path(const char *path, long flags) {
    register long x8 __asm__("x8") = 56;
    register long x0 __asm__("x0") = AT_FDCWD;
    register long x1 __asm__("x1") = (long)path;
    register long x2 __asm__("x2") = flags | O_PATH | O_CLOEXEC;
    register long x3 __asm__("x3") = 0;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory");
    return x0;
}

static long raw_close_fd(long fd) {
    register long x8 __asm__("x8") = 57;
    register long x0 __asm__("x0") = fd;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8) : "memory");
    return x0;
}

static __thread const char *t_plain_host = NULL;
static __thread size_t t_plain_len = 0;

static int fd_is_at(long fd, const char *path, size_t len) {
    char link[32] = "/proc/self/fd/";
    char digits[24];
    int nd = 0;
    for (long v = fd; nd == 0 || v > 0; v /= 10) digits[nd++] = (char)('0' + v % 10);
    size_t at = 14;
    while (nd > 0) link[at++] = digits[--nd];
    link[at] = '\0';
    char real[PATH_MAX];
    long n = raw_readlinkat(AT_FDCWD, link, real, sizeof(real));
    return n == (long)len && memcmp(real, path, len) == 0;
}

static int prefix_has_no_links(const char *host, size_t dir_len, size_t src_len) {
    char dir[PATH_MAX];
    if (dir_len <= src_len || dir_len >= sizeof(dir)) return 0;
    memcpy(dir, host, dir_len);
    dir[dir_len] = '\0';
    size_t at = dir_len;
    for (;;) {
        long fd = raw_open_path(dir, O_NOFOLLOW);
        if (fd >= 0) {
            char target[2];
            int plain = fd_is_at(fd, dir, at) && raw_readlinkat((int)fd, "", target, sizeof(target)) < 0;
            raw_close_fd(fd);
            return plain;
        }
        if (fd != -ENOENT && fd != -ENOTDIR) return 0;
        while (at > src_len && dir[at] != '/') at--;
        if (at <= src_len) return 0;
        dir[at] = '\0';
    }
}

static int path_has_no_links(const char *host, size_t len, size_t dir_len, size_t src_len) {
    t_plain_host = NULL;
    long fd = raw_open_path(host, O_NOFOLLOW);
    if (fd >= 0) {
        char target[2];
        int plain = fd_is_at(fd, host, len) && raw_readlinkat((int)fd, "", target, sizeof(target)) < 0;
        raw_close_fd(fd);
        if (plain) {
            t_plain_host = host;
            t_plain_len = len;
            return 1;
        }
        return prefix_has_no_links(host, dir_len, src_len);
    }
    if (!prefix_has_no_links(host, dir_len, src_len)) return 0;
    if (fd == -ENOENT) {
        t_plain_host = host;
        t_plain_len = len;
    }
    return 1;
}

static int known_plain(const char *host) {
    int plain = t_plain_host == host && strlen(host) == t_plain_len;
    t_plain_host = NULL;
    return plain;
}

static int fs_type_holds_no_links(const char *type) {
    return strcmp(type, "vfat") == 0 || strcmp(type, "exfat") == 0 || strcmp(type, "msdos") == 0 ||
           strcmp(type, "sdfat") == 0;
}

struct mount_scan {
    const char *src;
    size_t src_len;
    size_t best_len;
    int best_plain;
    int best_fuse;
    char best_name[256];
    int nested_links;
    int incomplete;
    int ambiguous;
    int lower_count;
    char lower[16][256];
};

static int is_volume_fuse_point(const char *point, const char *name) {
    static const char *const roots[] = {"/mnt/user/", "/mnt/installer/", "/mnt/androidwritable/"};
    const char *rest = NULL;
    if (strncmp(point, "/storage/", 9) == 0) {
        rest = point + 9;
    } else {
        for (size_t i = 0; i < sizeof(roots) / sizeof(roots[0]) && !rest; i++) {
            size_t len = strlen(roots[i]);
            if (strncmp(point, roots[i], len) != 0) continue;
            const char *p = point + len;
            if (*p < '0' || *p > '9') return 0;
            while (*p >= '0' && *p <= '9') p++;
            if (*p != '/') return 0;
            rest = p + 1;
        }
    }
    return rest && rest == name && name[0];
}

static void restore_mount_name(char *name) {
    char *out = name;
    for (const char *p = name; *p; p++) {
        if (p[0] == '\\' && p[1] >= '0' && p[1] <= '3' && p[2] >= '0' && p[2] <= '7' && p[3] >= '0' && p[3] <= '7') {
            *out++ = (char)((p[1] - '0') * 64 + (p[2] - '0') * 8 + p[3] - '0');
            p += 3;
        } else {
            *out++ = *p;
        }
    }
    *out = '\0';
}

static void mount_scan_line(struct mount_scan *scan, char *line) {
    char *field[5];
    char *p = line;
    for (int i = 0; i < 5; i++) {
        while (*p == ' ') p++;
        field[i] = p;
        while (*p && *p != ' ') p++;
        if (!*p) return;
        *p++ = '\0';
    }
    char *sep = strstr(p, " - ");
    if (!sep) return;
    char *type = sep + 3;
    char *source = strchr(type, ' ');
    if (!source) return;
    *source++ = '\0';
    char *end = strchr(source, ' ');
    if (end) *end = '\0';
    restore_mount_name(field[4]);
    const char *point = field[4];
    size_t point_len = strlen(point);
    int plain = fs_type_holds_no_links(type);
    const char *name = strrchr(point, '/');
    name = name ? name + 1 : point;
    if (plain && strncmp(point, "/mnt/media_rw/", 14) == 0 && !strchr(point + 14, '/') && name[0] &&
        strlen(name) < sizeof(scan->lower[0]) && scan->lower_count < 16)
        ddnatv_copy_cstr(scan->lower[scan->lower_count++], sizeof(scan->lower[0]), name);
    if (point_len > scan->src_len && is_path_prefix(point, scan->src, scan->src_len)) {
        if (!plain) scan->nested_links = 1;
        return;
    }
    int covers = point_len == 1 ? point[0] == '/' : is_path_prefix(scan->src, point, point_len);
    if (!covers || (point_len < scan->best_len && scan->best_len != 0)) return;
    if (point_len == scan->best_len) scan->ambiguous = 1;
    scan->best_len = point_len;
    scan->best_plain = plain;
    scan->best_fuse = strcmp(type, "fuse") == 0 && strcmp(source, "/dev/fuse") == 0 && is_volume_fuse_point(point, name);
    ddnatv_copy_cstr(scan->best_name, sizeof(scan->best_name), strlen(name) < sizeof(scan->best_name) ? name : "");
}

static long raw_open_read(const char *path) {
    register long x8 __asm__("x8") = 56;
    register long x0 __asm__("x0") = AT_FDCWD;
    register long x1 __asm__("x1") = (long)path;
    register long x2 __asm__("x2") = O_RDONLY | O_CLOEXEC;
    register long x3 __asm__("x3") = 0;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3) : "memory");
    return x0;
}

static long raw_read_fd(long fd, char *buf, size_t size) {
    register long x8 __asm__("x8") = 63;
    register long x0 __asm__("x0") = fd;
    register long x1 __asm__("x1") = (long)buf;
    register long x2 __asm__("x2") = (long)size;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2) : "memory");
    return x0;
}

#define MOUNTS_UNREAD ((size_t)-1)

static int is_never_a_card(const char *src) {
    return is_path_prefix(src, "/data", 5) || is_path_prefix(src, "/proc", 5) ||
           is_path_prefix(src, "/sys", 4) || is_path_prefix(src, "/dev", 4);
}

static size_t mount_holds_no_links(const char *src, size_t src_len) {
    // Android's private data and virtual filesystems support links. Walk them normally
    // instead of reading the entire mount table in every short-lived guest process.
    if (is_never_a_card(src)) return 0;
    if (src_len == 0 || src_len >= PATH_MAX) return 0;
    long fd = raw_open_read(g_mount_table);
    if (fd < 0) return MOUNTS_UNREAD;
    struct mount_scan *scan = calloc(1, sizeof(*scan));
    if (!scan) { raw_close_fd(fd); return MOUNTS_UNREAD; }
    scan->src = src;
    scan->src_len = src_len;
    char line[4096];
    size_t used = 0;
    int skipping = 0;
    char chunk[4096];
    long n;
    while ((n = raw_read_fd(fd, chunk, sizeof(chunk))) > 0 || n == -EINTR) {
        for (long i = 0; i < n; i++) {
            char c = chunk[i];
            if (c == '\n') {
                if (!skipping) {
                    line[used] = '\0';
                    mount_scan_line(scan, line);
                }
                used = 0;
                skipping = 0;
            } else if (used + 1 < sizeof(line)) {
                line[used++] = c;
            } else {
                skipping = 1;
                scan->incomplete = 1;
            }
        }
    }
    raw_close_fd(fd);
    size_t none = 0;
    if (n == 0 && used == 0 && !scan->incomplete && !scan->ambiguous && scan->best_len && !scan->nested_links) {
        if (scan->best_plain) none = scan->best_len;
        else if (scan->best_fuse && scan->best_name[0])
            for (int i = 0; i < scan->lower_count && !none; i++) none = strcmp(scan->lower[i], scan->best_name) == 0 ? scan->best_len : 0;
    }
    free(scan);
    return n < 0 ? MOUNTS_UNREAD : none;
}

#define CARD_LINK_SIZE 4111
static const char card_link_magic[16] = {'\0', 'D', 'r', 'o', 'i', 'd', 'D', 'e', 'c', 'k', ' ', 'l', 'i', 'n', 'k', '\n'};
static int g_card_links = 0;
static int g_card_links_unannounced = 0;
static __thread unsigned t_card_links_followed = 0;
static __thread unsigned t_card_links_read = 0;
static __thread int t_card_link_error = 0;
static __thread unsigned t_folder_links_removed = 0;
static __thread unsigned t_magic_links_removed = 0;
#define CARD_LINKS_GUEST "/var/lib/ddnatv/card-links"

static long raw_call5(long number, long a, long b, long c, long d, long e) {
    register long x8 __asm__("x8") = number;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x4 __asm__("x4") = e;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4) : "memory");
    return x0;
}

static long raw_call4(long number, long a, long b, long c, long d) {
    return raw_call5(number, a, b, c, d, 0);
}

static long raw_fstatat(int dirfd, const char *path, struct stat *st, int flags) {
    return raw_call4(SYS_newfstatat, dirfd, (long)path, (long)st, flags);
}

static int create_empty(const char *path) {
    long fd = raw_call4(SYS_openat, AT_FDCWD, (long)path, O_WRONLY | O_CREAT | O_CLOEXEC, 0600);
    if (fd >= 0) raw_close_fd(fd);
    return fd < 0 ? (int)fd : 0;
}

static size_t card_mark_path(const char *dir, size_t len, char *out, size_t size) {
    size_t n = ddnatv_append(out, size, 0, dir, len);
    return ddnatv_append(out, size, n, "/.droiddeck-links", 17);
}

static size_t next_folder(const char *path, size_t len) {
    if (path[len] == '/') len++;
    while (path[len] && path[len] != '/') len++;
    return len;
}

static int card_is_marked(const char *src, size_t top) {
    char mark[PATH_MAX];
    for (size_t len = top, last = 0; len != last; last = len, len = next_folder(src, len)) {
        card_mark_path(src, len, mark, sizeof(mark));
        if (raw_call4(SYS_faccessat, AT_FDCWD, (long)mark, F_OK, 0) == 0) return 1;
    }
    return 0;
}

static int mark_card(const char *src, size_t top) {
    char mark[PATH_MAX];
    int failed = 0;
    for (size_t len = top, last = 0; len != last; last = len, len = next_folder(src, len)) {
        card_mark_path(src, len, mark, sizeof(mark));
        failed = create_empty(mark);
        if (!failed) break;
    }
    if (failed) return failed;
    card_mark_path(src, strlen(src), mark, sizeof(mark));
    create_empty(mark);
    return 0;
}

static int bind_holds_no_links(struct ddnatv_bind *b);

static struct ddnatv_bind *bind_of_source(const char *host) {
    struct ddnatv_bind *best = NULL;
    for (int i = 0; i < g_nbinds; i++) {
        struct ddnatv_bind *b = &g_binds[i];
        if (b->identity || !is_path_prefix(host, b->src, b->src_len)) continue;
        if (!best || b->src_len > best->src_len) best = b;
    }
    return best;
}

static size_t card_links_path(char *out, size_t size) {
    size_t n = ddnatv_append(out, size, 0, g_ddnatv_root, g_ddnatv_root_len);
    return ddnatv_append(out, size, n, CARD_LINKS_GUEST, sizeof(CARD_LINKS_GUEST) - 1);
}

static const char *path_that_fails(char *out, size_t size) {
    size_t n = card_links_path(out, size);
    ddnatv_append(out, size, n, "/loop", 5);
    return out;
}

static int settle_state(int *state, int found) {
    int known = 0;
    return __atomic_compare_exchange_n(state, &known, found, 0, __ATOMIC_RELAXED, __ATOMIC_RELAXED) ? found : known;
}

static int card_links_exist(void) {
    int known = __atomic_load_n(&g_card_links, __ATOMIC_RELAXED);
    if (known == 0) {
        if (g_nbinds == 0 || g_ddnatv_root_len == 0) return 0;
        char path[PATH_MAX];
        struct stat st;
        card_links_path(path, sizeof(path));
        int found = raw_fstatat(AT_FDCWD, path, &st, AT_SYMLINK_NOFOLLOW) == 0 ? 2 : 1;
        if (found == 1 && raw_call4(SYS_getcwd, (long)path, sizeof(path), 0, 0) > 0) {
            struct ddnatv_bind *b = bind_of_source(path);
            if (b) bind_holds_no_links(b);
        }
        known = settle_state(&g_card_links, found);
    }
    return known == 2;
}

static int announce_card_links(void) {
    if (__atomic_load_n(&g_card_links, __ATOMIC_RELAXED) == 2 &&
        !__atomic_load_n(&g_card_links_unannounced, __ATOMIC_RELAXED)) return 1;
    char path[PATH_MAX];
    size_t n = card_links_path(path, sizeof(path));
    char *name = path + n - 10;
    name[-1] = '\0';
    raw_call4(SYS_mkdirat, AT_FDCWD, (long)path, 0700, 0);
    name[-1] = '/';
    long made = raw_call4(SYS_symlinkat, (long)name, AT_FDCWD, (long)path, 0);
    if (made != 0 && made != -EEXIST) return 0;
    __atomic_store_n(&g_card_links_unannounced, 0, __ATOMIC_RELAXED);
    __atomic_store_n(&g_card_links, 2, __ATOMIC_RELAXED);
    return 1;
}

static int is_no_card_link(long read) {
    return read == -EINVAL || read == -ENOENT || read == -ENOTDIR;
}

static long read_card_link(const char *host, char *target, size_t size) {
    struct stat st;
    long looked = raw_fstatat(AT_FDCWD, host, &st, AT_SYMLINK_NOFOLLOW);
    if (looked != 0) return looked;
    if (!S_ISREG(st.st_mode) || st.st_size != CARD_LINK_SIZE) return -EINVAL;
    long fd = raw_open_read(host);
    if (fd < 0) return fd;
    char data[CARD_LINK_SIZE + 1];
    size_t used = 0;
    long n = 0;
    while (used < CARD_LINK_SIZE) {
        n = raw_read_fd(fd, data + used, CARD_LINK_SIZE - used);
        if (n == -EINTR) continue;
        if (n <= 0) break;
        used += (size_t)n;
    }
    raw_close_fd(fd);
    if (n < 0) return n;
    data[CARD_LINK_SIZE] = '\0';
    if (used != CARD_LINK_SIZE || memcmp(data, card_link_magic, sizeof(card_link_magic)) != 0) return -EINVAL;
    size_t len = strlen(data + sizeof(card_link_magic));
    if (len == 0) return -EINVAL;
    if (len > size) len = size;
    memcpy(target, data + sizeof(card_link_magic), len);
    return (long)len;
}

static long fill_card_link(const char *host, const char *data) {
    long fd = raw_call4(SYS_openat, AT_FDCWD, (long)host, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0644);
    if (fd < 0) return fd;
    size_t used = 0;
    long n = 0;
    while (used < CARD_LINK_SIZE) {
        n = raw_call4(SYS_write, fd, (long)(data + used), (long)(CARD_LINK_SIZE - used), 0);
        if (n == -EINTR) continue;
        if (n <= 0) break;
        used += (size_t)n;
    }
    struct stat made, named;
    int known = raw_fstatat((int)fd, "", &made, AT_EMPTY_PATH) == 0;
    long failed = raw_close_fd(fd);
    if (used < CARD_LINK_SIZE) failed = n < 0 ? n : -ENOSPC;
    if (failed && known && raw_fstatat(AT_FDCWD, host, &named, AT_SYMLINK_NOFOLLOW) == 0 &&
        made.st_dev == named.st_dev && made.st_ino == named.st_ino)
        raw_call4(SYS_unlinkat, AT_FDCWD, (long)host, 0, 0);
    return failed;
}

static long claim_card_link(const char *made, const char *host) {
    struct stat claimed, named;
    long fd = raw_call4(SYS_openat, AT_FDCWD, (long)host, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0644);
    if (fd < 0) return fd;
    long failed = raw_fstatat((int)fd, "", &claimed, AT_EMPTY_PATH);
    raw_close_fd(fd);
    if (!failed) failed = raw_fstatat(AT_FDCWD, host, &named, AT_SYMLINK_NOFOLLOW);
    if (failed) return failed;
    if (claimed.st_dev != named.st_dev || claimed.st_ino != named.st_ino || named.st_size != 0) return -EEXIST;
    failed = raw_call4(SYS_renameat, AT_FDCWD, (long)made, AT_FDCWD, (long)host);
    if (failed) raw_call4(SYS_unlinkat, AT_FDCWD, (long)host, 0, 0);
    return failed;
}

static long write_card_link(const char *host, const char *target) {
    static unsigned made_count = 0;
    char data[CARD_LINK_SIZE], made[PATH_MAX];
    memset(data, 0, sizeof(data));
    memcpy(data, card_link_magic, sizeof(card_link_magic));
    ddnatv_copy_cstr(data + sizeof(card_link_magic), sizeof(data) - sizeof(card_link_magic), target);
    int dir_len = (int)(strrchr(host, '/') - host);
    long failed = -EEXIST;
    for (int tries = 0; tries < 16 && failed == -EEXIST; tries++) {
        int len = snprintf(made, sizeof(made), "%.*s/.droiddeck-link-%ld-%u", dir_len, host,
                           raw_call4(SYS_gettid, 0, 0, 0, 0), __atomic_fetch_add(&made_count, 1, __ATOMIC_RELAXED));
        if (len >= (int)sizeof(made)) return -ENAMETOOLONG;
        failed = fill_card_link(made, data);
    }
    if (failed) return failed;
    failed = raw_call5(SYS_renameat2, AT_FDCWD, (long)made, AT_FDCWD, (long)host, RENAME_NOREPLACE);
    if (failed == -EINVAL || failed == -ENOSYS || failed == -EOPNOTSUPP) failed = claim_card_link(made, host);
    if (failed) raw_call4(SYS_unlinkat, AT_FDCWD, (long)made, 0, 0);
    return failed;
}

static void meet_marked_card(void) {
    if (announce_card_links()) return;
    __atomic_store_n(&g_card_links_unannounced, 1, __ATOMIC_RELAXED);
    __atomic_store_n(&g_card_links, 2, __ATOMIC_RELAXED);
}

static void meet_cards_of_this_launch(void) {
    if (card_links_exist()) return;
    for (int i = 0; i < g_nbinds; i++) {
        struct ddnatv_bind *b = &g_binds[i];
        if (b->identity || is_never_a_card(b->src) || !card_is_marked(b->src, next_folder(b->src, 0))) continue;
        meet_marked_card();
        return;
    }
}

static int bind_holds_no_links(struct ddnatv_bind *b) {
    int state = __atomic_load_n(&b->links, __ATOMIC_RELAXED);
    if (state == 0) {
        size_t top = mount_holds_no_links(b->src, b->src_len);
        if (top == MOUNTS_UNREAD) return 0;
        state = top ? 2 : 1;
        if (top) __atomic_store_n(&b->card_len, top, __ATOMIC_RELAXED);
        if (top && card_is_marked(b->src, top)) {
            state = 3;
            meet_marked_card();
        }
        state = settle_state(&b->links, state);
    } else if (state == 4 && __atomic_load_n(&g_card_links, __ATOMIC_RELAXED) == 2) {
        int marked = card_is_marked(b->src, __atomic_load_n(&b->card_len, __ATOMIC_RELAXED));
        if (marked) meet_marked_card();
        __atomic_compare_exchange_n(&b->links, &state, marked ? 3 : 2, 0, __ATOMIC_RELAXED, __ATOMIC_RELAXED);
    }
    return state != 1;
}

static void recheck_card_links(void) {
    int unmarked = 0;
    for (int i = 0; i < g_nbinds; i++) {
        int state = 2;
        unmarked |= __atomic_compare_exchange_n(&g_binds[i].links, &state, 4, 0, __ATOMIC_RELAXED, __ATOMIC_RELAXED) || state == 4;
    }
    int none = 1;
    if (unmarked) __atomic_compare_exchange_n(&g_card_links, &none, 0, 0, __ATOMIC_RELAXED, __ATOMIC_RELAXED);
}

static int on_marked_card(const char *host) {
    if (!card_links_exist() || !host || host[0] != '/') return 0;
    struct ddnatv_bind *b = bind_of_source(host);
    if (!b) return 0;
    bind_holds_no_links(b);
    int state = __atomic_load_n(&b->links, __ATOMIC_RELAXED);
    return state == 3 || (state == 0 && !is_never_a_card(b->src) && card_is_marked(b->src, next_folder(b->src, 0)));
}

// The app's own files there are never links, and asking the card costs as much as opening the file
static int is_no_link_on_card(const char *host) {
    if (!g_card_any || strncmp(host, g_card_any->src, g_card_files_len) != 0) return 0;
    host += g_card_files_len;
    return strncmp(host, "/programs/", 10) == 0 || strncmp(host, "/proton/", 8) == 0 || strncmp(host, "/caches/windows-", 16) == 0;
}

static long read_link_or_card_link(const char *host, char *target, size_t size) {
    if (is_no_link_on_card(host)) return -EINVAL;
    long n = raw_readlinkat(AT_FDCWD, host, target, size);
    if (n != -EINVAL || !on_marked_card(host)) return n;
    n = read_card_link(host, target, size);
    if (n > 0) t_card_links_followed++;
    else if (n < 0 && !is_no_card_link(n) && n != -EACCES) t_card_link_error = (int)-n;
    return n;
}

static long find_real_place(int dirfd, const char *path, char *host, size_t size) {
    char given[PATH_MAX];
    size_t used = 0;
    if (path[0] != '/') {
        if (dirfd == AT_FDCWD) used = ddnatv_copy_cstr(given, sizeof(given), "/proc/self/cwd/");
        else used = (size_t)snprintf(given, sizeof(given), "/proc/self/fd/%d/", dirfd);
    }
    size_t len = strlen(path);
    while (len > 1 && path[len - 1] == '/') len--;
    if (used + len >= sizeof(given)) return -ENAMETOOLONG;
    memcpy(given + used, path, len);
    given[used + len] = '\0';
    long dir_len = raw_link_dir(given, host, size);
    const char *name = strrchr(given, '/');
    if (dir_len <= 0) return dir_len ? dir_len : -ENOENT;
    if ((size_t)dir_len + strlen(name) >= size) return -ENAMETOOLONG;
    ddnatv_copy_cstr(host + dir_len, size - (size_t)dir_len, name);
    return 0;
}

static int real_place(int dirfd, const char *path, char *host, size_t size) {
    return find_real_place(dirfd, path, host, size) == 0;
}

static int may_be_marked(struct ddnatv_bind *b) {
    if (b->identity) return 0;
    bind_holds_no_links(b);
    int state = __atomic_load_n(&b->links, __ATOMIC_RELAXED);
    return state == 3 || state == 0;
}

static int may_share_a_marked_card(int dirfd, const char *path) {
    struct stat entry, card;
    if (raw_fstatat(dirfd, path, &entry, AT_SYMLINK_NOFOLLOW) != 0) return 0;
    for (int i = 0; i < g_nbinds; i++) {
        struct ddnatv_bind *b = &g_binds[i];
        if (may_be_marked(b) && raw_fstatat(AT_FDCWD, b->src, &card, 0) == 0 && card.st_dev == entry.st_dev) return 1;
    }
    return 0;
}

static long mark_cards_of(const char *host) {
    for (int i = 0; i < g_nbinds; i++) {
        struct ddnatv_bind *cover = &g_binds[i];
        if (cover->identity || !is_path_prefix(host, cover->src, cover->src_len) || !bind_holds_no_links(cover)) continue;
        size_t top = __atomic_load_n(&cover->card_len, __ATOMIC_RELAXED);
        if (__atomic_load_n(&cover->links, __ATOMIC_RELAXED) == 3 && card_is_marked(cover->src, top)) continue;
        long failed = mark_card(cover->src, top);
        if (failed) return failed;
        __atomic_store_n(&cover->links, 3, __ATOMIC_RELAXED);
    }
    return announce_card_links() ? 0 : -EPERM;
}

static int make_card_link(const char *target, int dirfd, const char *link) {
    if (g_nbinds == 0 || !target || !link || !link[0] || (link[0] == '/' && get_rootfs_subpath(link))) return 0;
    char host[PATH_MAX];
    if (link[strlen(link) - 1] == '/' || !real_place(dirfd, link, host, sizeof(host))) return 0;
    struct ddnatv_bind *b = bind_of_source(host);
    if (!b || !bind_holds_no_links(b)) return 0;
    struct stat st;
    long failed = target[0] ? 0 : -ENOENT;
    if (!failed && raw_fstatat(AT_FDCWD, host, &st, AT_SYMLINK_NOFOLLOW) == 0) failed = -EEXIST;
    if (!failed && strlen(target) >= CARD_LINK_SIZE - sizeof(card_link_magic)) failed = -ENAMETOOLONG;
    if (!failed) failed = mark_cards_of(host);
    if (!failed) failed = write_card_link(host, target);
    if (!failed) return 1;
    errno = (int)-failed;
    return -1;
}

static int card_links_can_move(int from_fd, const char *from, int to_fd, const char *to) {
    if (!card_links_exist() || !from || !to || !from[0] || !to[0]) return 1;
    char from_host[PATH_MAX], to_host[PATH_MAX];
    long failed = find_real_place(from_fd, from, from_host, sizeof(from_host));
    if (failed ? !may_share_a_marked_card(from_fd, from) : !on_marked_card(from_host)) return 1;
    if (!failed) failed = find_real_place(to_fd, to, to_host, sizeof(to_host));
    if (failed) {
        errno = (int)-failed;
        return 0;
    }
    struct ddnatv_bind *source = bind_of_source(from_host), *place = bind_of_source(to_host);
    struct stat a, b;
    char target[PATH_MAX];
    if (place == source || raw_fstatat(AT_FDCWD, from_host, &a, AT_SYMLINK_NOFOLLOW) != 0) return 1;
    long read = S_ISDIR(a.st_mode) ? 1 : read_card_link(from_host, target, sizeof(target));
    if (is_no_card_link(read)) return 1;
    if (!place || (read < 0 && read != -EACCES)) {
        errno = read < 0 && read != -EACCES ? (int)-read : EXDEV;
        return 0;
    }
    if (raw_fstatat(AT_FDCWD, source->src, &a, 0) != 0 ||
        raw_fstatat(AT_FDCWD, place->src, &b, 0) != 0 || a.st_dev != b.st_dev) return 1;
    failed = mark_cards_of(to_host);
    if (!failed && !on_marked_card(to_host)) failed = -EXDEV;
    if (failed) errno = (int)-failed;
    return !failed;
}
#endif

static const char *resolve_links_after(const char *host, size_t src_len, char *buffer, size_t bufsize, int check_plain) {
#if defined(__aarch64__)
    size_t len = strlen(host);
    if (len >= PATH_MAX) return host;
    if (t_bind_link_depth >= 8) {
        struct stat st;
        if (!on_marked_card(host) || raw_fstatat(AT_FDCWD, host, &st, AT_SYMLINK_NOFOLLOW) != -ENOTDIR) return host;
        return path_that_fails(buffer, bufsize);
    }
    const char *last = strrchr(host, '/');
    size_t dir_len = last ? (size_t)(last - host) : 0;
    if (check_plain && dir_len > src_len && path_has_no_links(host, len, dir_len, src_len)) return host == buffer ? buffer : host;
    for (size_t i = src_len + 1; i < len; i++) {
        if (host[i] != '/') continue;
        char prefix[PATH_MAX];
        memcpy(prefix, host, i);
        prefix[i] = '\0';
        char target[PATH_MAX];
        long n = read_link_or_card_link(prefix, target, sizeof(target) - 1);
        if (n <= 0) continue;
        target[n] = '\0';
        char guest[PATH_MAX];
        if (target[0] != '/') {
            if (!relative_link_into_bind(prefix, target, host + i, guest, sizeof(guest))) continue;
        } else {
            size_t used = ddnatv_append(guest, sizeof(guest), 0, target, (size_t)n);
            ddnatv_append(guest, sizeof(guest), used, host + i, len - i);
        }
        t_bind_link_depth++;
        const char *mapped = rewrite_path_in_root(guest, buffer, bufsize);
        if (mapped != buffer) ddnatv_copy_cstr(buffer, bufsize, mapped);
        t_bind_link_depth--;
        return buffer;
    }
#else
    (void)src_len; (void)bufsize; (void)check_plain;
#endif
    return host == buffer ? buffer : host;
}

#if defined(__aarch64__)
#define CARD_LINK_CROSSED 1
#define CARD_LINK_LAST 2

static int meet_card_link(const char *host, size_t src_len, char *buffer, size_t bufsize) {
    if (!on_marked_card(host)) return 0;
    struct stat st;
    long found = raw_fstatat(AT_FDCWD, host, &st, AT_SYMLINK_NOFOLLOW);
    t_plain_host = NULL;
    if (found == -ENOTDIR) {
        char before[PATH_MAX];
        ddnatv_copy_cstr(before, sizeof(before), host);
        const char *walked = resolve_links_after(host, src_len, buffer, bufsize, 0);
        return walked == buffer && strcmp(before, buffer) != 0 ? CARD_LINK_CROSSED : 0;
    }
    return found == 0 && S_ISREG(st.st_mode) && st.st_size == CARD_LINK_SIZE ? CARD_LINK_LAST : 0;
}

static int real_path_of(const char *path, char *out, size_t size) {
    long fd = raw_open_path(path, 0);
    if (fd < 0) return 0;
    char link[32];
    snprintf(link, sizeof(link), "/proc/self/fd/%ld", fd);
    long n = raw_readlinkat(AT_FDCWD, link, out, size - 1);
    raw_close_fd(fd);
    if (n <= 0 || out[0] != '/') return 0;
    out[n] = '\0';
    return 1;
}

static const char *meet_card_link_through_links(const char *host, char *buffer, size_t bufsize) {
    if (t_bind_link_depth >= 8 || !card_links_exist()) return NULL;
    struct stat st;
    long found = raw_fstatat(AT_FDCWD, host, &st, AT_SYMLINK_NOFOLLOW);
    if (found != -ENOTDIR && (found != 0 || !S_ISREG(st.st_mode) || st.st_size != CARD_LINK_SIZE)) return NULL;
    char prefix[PATH_MAX], real[PATH_MAX];
    size_t len = ddnatv_copy_cstr(prefix, sizeof(prefix), host);
    for (size_t i = 1; i <= len; i++) {
        if (i < len && prefix[i] != '/') continue;
        prefix[i] = '\0';
        if (raw_fstatat(AT_FDCWD, prefix, &st, 0) != 0) return NULL;
        if (S_ISDIR(st.st_mode)) {
            if (i < len) prefix[i] = '/';
            continue;
        }
        if (!S_ISREG(st.st_mode) || st.st_size != CARD_LINK_SIZE || !real_path_of(prefix, real, sizeof(real)) ||
            !on_marked_card(real)) return NULL;
        normalize_path(prefix);
        if (strcmp(prefix, real) != 0) t_folder_links_removed++;
        size_t used = strlen(real);
        if (used + len - i >= sizeof(real)) return NULL;
        ddnatv_append(real, sizeof(real), used, host + i, len - i);
        t_bind_link_depth++;
        const char *mapped = rewrite_path_in_root(real, buffer, bufsize);
        if (mapped != buffer) ddnatv_copy_cstr(buffer, bufsize, mapped);
        t_bind_link_depth--;
        return buffer;
    }
    return NULL;
}
#endif

static const char *past_descriptor_link(const char *path, char *buffer, size_t bufsize) {
#if defined(__aarch64__)
    if (!path || strncmp(path, "/proc/", 6) != 0 || !card_links_exist()) return NULL;
    const char *fds = strstr(path, "/fd/");
    if (!(fds && strchr(fds + 4, '/')) && !strstr(path, "/cwd/")) return NULL;
    struct stat st;
    if (raw_fstatat(AT_FDCWD, path, &st, AT_SYMLINK_NOFOLLOW) != -ENOTDIR) return NULL;
    const char *past = meet_card_link_through_links(path, buffer, bufsize);
    if (past) t_magic_links_removed++;
    return past;
#else
    (void)path; (void)buffer; (void)bufsize;
    return NULL;
#endif
}

static const char *resolve_bind_links(const char *host, size_t src_len, char *buffer, size_t bufsize) {
    return resolve_links_after(host, src_len, buffer, bufsize, 1);
}

// Wine opens every file through its prefix's drive link (dosdevices/z: -> /), so the link must be
// followed in the guest's view even where the prefix is plain rootfs: the kernel would look for the
// rest of the path on Android's own tree. Only that component is checked, not each one of every path.
static const char *resolve_drive_links(const char *host, char *buffer, size_t bufsize) {
    const char *devices = strstr(host, "/dosdevices/");
    if (!devices) return host;
    return resolve_links_after(host, (size_t)(devices - host) + 11, buffer, bufsize, 0);
}

static const char *resolve_root_links(const char *host, char *buffer, size_t bufsize) {
#if defined(__aarch64__)
    const char *card = meet_card_link_through_links(host, buffer, bufsize);
    if (card) return card;
#endif
    return resolve_drive_links(host, buffer, bufsize);
}

// Maps an absolute Ubuntu path into the rootfs. Returns `path` (possibly advanced past
// redundant leading "/" and "/." components) when it needs no change, else `buffer`.
static const char *rewrite_normalized_in_root(const char *path, char *buffer, size_t bufsize) {
    char normalized[PATH_MAX];
    ddnatv_copy_cstr(normalized, sizeof(normalized), path);
    normalize_path(normalized);
    const char *mapped = rewrite_path_in_root(normalized, buffer, bufsize);
    if (mapped != buffer) ddnatv_copy_cstr(buffer, bufsize, mapped);
    return buffer;
}

static const char *rewrite_at_in_root(const char *path, char *buffer, size_t bufsize, int fd, size_t base_len) {
    if (!path) return NULL;
    if (path[0] != '/' || g_ddnatv_root_len == 0) return path;

    // Strip multiple redundant leading slashes: //foo -> /foo
    while (path[0] == '/' && path[1] == '/') {
        path++;
    }

    // Strip leading /./: /./boot -> /boot
    while (path[0] == '/' && path[1] == '.' && (path[2] == '/' || path[2] == '\0')) {
        if (path[2] == '/') {
            path += 2;
        } else {
            path = "/";
            break;
        }
    }

    if (strstr(path, "/..") && climbs_past_root("", path)) return rewrite_normalized_in_root(path, buffer, bufsize);

    // Root directory
    if (path[1] == '\0') {
        ddnatv_append(buffer, bufsize, 0, g_ddnatv_root, g_ddnatv_root_len);
        return buffer;
    }

#ifndef DDNATV_HOST_TEST
    if (path[1] == 'p' && strncmp(path, "/proc/", 6) == 0 && (path[6] == '.' || path[6] == 's' || path[6] == 't' || (path[6] >= '1' && path[6] <= '9'))) {
        const char *other = proc_root_host(path, buffer, bufsize, 0, 0);
        if (other) return other;
    }
#endif
    const char *past = past_descriptor_link(path, buffer, bufsize);
    if (past) return past;

    for (int i = 0; i < g_nbinds; i++) {
        const struct ddnatv_bind *b = &g_binds[i];
        if (path[1] == b->dst[1] && is_path_prefix(path, b->dst, b->dst_len)) {
            if (b->identity) return path;
            if (strstr(path + b->dst_len, "/..") && climbs_past_root("", path + b->dst_len))
                return rewrite_normalized_in_root(path, buffer, bufsize);
            size_t n = ddnatv_append(buffer, bufsize, 0, b->src, b->src_len);
            n = ddnatv_append(buffer, bufsize, n, path + b->dst_len, strlen(path + b->dst_len));
#if defined(__aarch64__)
            if (bind_holds_no_links(&g_binds[i])) {
                if (meet_card_link(buffer, b->src_len, buffer, bufsize)) return buffer;
                // A recorded mount ancestor can be renamed while its descriptor is still open.
                if (fd >= 0 && b->dst_len <= base_len && n + 1 < bufsize &&
                    !strstr(path, "/.") && !strstr(path, "//") && !is_path_prefix(path, "/proc", 5) &&
                    fd_is_at(fd, buffer, b->src_len + base_len - b->dst_len)) return NULL;
                t_plain_host = buffer;
                t_plain_len = n;
                return buffer;
            }
#endif
            return resolve_bind_links(buffer, b->src_len, buffer, bufsize);
        }
    }

    // The primary user's lexical and kernel spellings refer to the same rooted file.
    const char *alias = ddnatv_root_alias_suffix(path, g_ddnatv_root);
    const char *sub = alias ? alias : get_rootfs_subpath(path);
    if (sub != NULL) {
        if (sub[0] == '/' && t_bind_link_depth < 8) {
            for (int i = 0; i < g_nbinds; i++) {
                const struct ddnatv_bind *b = &g_binds[i];
                if (b->identity || sub[1] != b->dst[1] || !is_path_prefix(sub, b->dst, b->dst_len)) continue;
                char guest[PATH_MAX];
                ddnatv_copy_cstr(guest, sizeof(guest), sub);
                t_bind_link_depth++;
                const char *mapped = rewrite_path_in_root(guest, buffer, bufsize);
                if (mapped != buffer) ddnatv_copy_cstr(buffer, bufsize, mapped);
                t_bind_link_depth--;
                return buffer;
            }
        }
        if (alias) {
            size_t suffix_len = strlen(alias);
            // Keep the original path if reconstruction cannot preserve it in full.
            if (g_ddnatv_root_len >= bufsize || suffix_len >= bufsize - g_ddnatv_root_len) return path;
            size_t len = ddnatv_append(buffer, bufsize, 0, g_ddnatv_root, g_ddnatv_root_len);
            ddnatv_append(buffer, bufsize, len, alias, suffix_len);
            return resolve_root_links(buffer, buffer, bufsize);
        }
        return resolve_root_links(path, buffer, bufsize);
    }

    // The real place of a mounted folder, which getcwd() and /proc/self/fd links answer for it: Steam
    // made a game's path from one on the SD card library and found no sekiro.exe in the rootfs
    for (int i = 0; i < g_nbinds; i++) {
        const struct ddnatv_bind *b = &g_binds[i];
        if (!b->identity && path[1] == b->src[1] && is_path_prefix(path, b->src, b->src_len)) {
#if defined(__aarch64__)
            if (meet_card_link(path, b->src_len, buffer, bufsize) == CARD_LINK_CROSSED) return buffer;
#endif
            return resolve_drive_links(path, buffer, bufsize);
        }
    }

    // POSIX shared memory (/dev/shm) redirection to The native userland rootfs tmp/shm
    if (strncmp(path, "/dev/shm", 8) == 0 && (path[8] == '/' || path[8] == '\0')) {
        size_t n = ddnatv_append(buffer, bufsize, 0, g_ddnatv_root, g_ddnatv_root_len);
        n = ddnatv_append(buffer, bufsize, n, "/tmp/shm", 8);
        ddnatv_append(buffer, bufsize, n, path + 8, strlen(path + 8));
        return buffer;
    }

    // Real host Android kernel & system mounts
    if (is_android_host_path(path)) {
        return path;
    }

    // Any other absolute path belongs to The native userland rootfs (/boot, /media, /snap, /etc, /usr, ...)
    size_t n = ddnatv_append(buffer, bufsize, 0, g_ddnatv_root, g_ddnatv_root_len);
    ddnatv_append(buffer, bufsize, n, path, strlen(path));
    return resolve_root_links(buffer, buffer, bufsize);
}

static const char *rewrite_path_in_root(const char *path, char *buffer, size_t bufsize) {
    return rewrite_at_in_root(path, buffer, bufsize, -1, 0);
}

// A link target the session's hook stored as a path in its rootfs, given back as the guest path it
// stands for (see g_link_root). Rewrites target[0..len) in place; returns the new length.
static size_t link_root_guest_target(char *target, size_t len) {
    if (!g_link_root_len || len < g_link_root_len || memcmp(target, g_link_root, g_link_root_len) != 0) return len;
    if (len == g_link_root_len) { target[0] = '/'; target[1] = '\0'; return 1; }
    if (target[g_link_root_len] != '/') return len;
    memmove(target, target + g_link_root_len, len - g_link_root_len + 1);
    return len - g_link_root_len;
}

// The guest path a symbolic link at absolute guest path `path` leads to, followed in the guest's
// view: the kernel resolves a relative target next to the link's real place, and in a mount that is
// elsewhere (Flatpak's /run/user/0/wayland-0 -> ../../flatpak/wayland-0, where /run/flatpak/wayland-0
// is another mount). Returns `path` when it is no link.
static const char *follow_guest_link_host(const char *path, char *out, size_t outsz, char *host_out, size_t host_outsz) {
#if defined(__aarch64__)
    const char *cur = path;
    for (int depth = 0; depth < 8; depth++) {
        char host_buf[PATH_MAX];
        t_plain_host = NULL;
        const char *host = rewrite_path_in_root(cur, host_buf, sizeof(host_buf));
        // /dev/stdin and /dev/fd are mounts of /proc/self/fd, whose links ("pipe:[123]") only the kernel opens
        if (strncmp(host, "/proc/", 6) == 0) return cur;
        char target[PATH_MAX];
        long n = known_plain(host) ? -EINVAL : read_link_or_card_link(host, target, sizeof(target) - 1);
        if (n <= 0) {
            if (host_out && cur == path) ddnatv_copy_cstr(host_out, host_outsz, host);
            return cur;
        }
        target[n] = '\0';
        n = (long)link_root_guest_target(target, (size_t)n);
        char joined[PATH_MAX];
        if (target[0] == '/') {
            ddnatv_copy_cstr(joined, sizeof(joined), target);
        } else {
            const char *slash = strrchr(cur, '/'), *dir = cur;
            size_t dir_len = slash ? (size_t)(slash - cur) : 0;
            char real_dir[PATH_MAX], guest_dir[PATH_MAX];
            if (on_marked_card(host) && raw_link_dir(host, real_dir, sizeof(real_dir)) > 0 &&
                guest_path_of_host_dir(real_dir, guest_dir, sizeof(guest_dir))) {
                dir = guest_dir;
                dir_len = strlen(guest_dir);
            }
            size_t used = ddnatv_append(joined, sizeof(joined), 0, dir, dir_len);
            used = ddnatv_append(joined, sizeof(joined), used, "/", 1);
            ddnatv_append(joined, sizeof(joined), used, target, strlen(target));
        }
        // lexically, as the guest sees it
        size_t len = 0;
        out[0] = '\0';
        for (const char *p = joined; *p;) {
            while (*p == '/') p++;
            const char *end = strchr(p, '/');
            size_t part = end ? (size_t)(end - p) : strlen(p);
            if (part == 0) break;
            if (part == 1 && p[0] == '.') {
            } else if (part == 2 && p[0] == '.' && p[1] == '.') {
                while (len > 0 && out[len - 1] != '/') len--;
                if (len > 0) len--;
                out[len] = '\0';
            } else if (len + 1 + part < outsz) {
                out[len++] = '/';
                memcpy(out + len, p, part);
                len += part;
                out[len] = '\0';
            }
            p += part;
        }
        if (len == 0) { out[0] = '/'; out[1] = '\0'; }
        cur = out;
    }
    char last[PATH_MAX], target[PATH_MAX];
    t_plain_host = NULL;
    const char *host = card_links_exist() ? rewrite_path_in_root(cur, last, sizeof(last)) : NULL;
    if (host && on_marked_card(host) && read_card_link(host, target, sizeof(target)) > 0) return CARD_LINKS_GUEST;
    return cur;
#else
    (void)out; (void)outsz; (void)host_out; (void)host_outsz;
    return path;
#endif
}

static const char *follow_guest_link(const char *path, char *out, size_t outsz) {
    return follow_guest_link_host(path, out, outsz, NULL, 0);
}

// On ENOENT, stat()/lstat()/readlink() retry /usr/bin <-> /bin and /usr/sbin <-> /sbin, for
// rootfs trees where bin and sbin are real directories. Returns 1 for the bin pair, 2 for the
// sbin pair (with the other spelling in `alt`), 0 when `sub` is in neither.
#define DDNATV_USRMERGE_BIN 1
#define DDNATV_USRMERGE_SBIN 2
static int usrmerge_alt_path(const char *sub, char *alt, size_t altsz) {
    const char *dir;
    const char *rest;
    int pair;
    if (strncmp(sub, "/usr/bin/", 9) == 0) {
        dir = "/bin/"; rest = sub + 9; pair = DDNATV_USRMERGE_BIN;
    } else if (strncmp(sub, "/bin/", 5) == 0) {
        dir = "/usr/bin/"; rest = sub + 5; pair = DDNATV_USRMERGE_BIN;
    } else if (strncmp(sub, "/usr/sbin/", 10) == 0) {
        dir = "/sbin/"; rest = sub + 10; pair = DDNATV_USRMERGE_SBIN;
    } else if (strncmp(sub, "/sbin/", 6) == 0) {
        dir = "/usr/sbin/"; rest = sub + 6; pair = DDNATV_USRMERGE_SBIN;
    } else {
        return 0;
    }
    size_t n = ddnatv_append(alt, altsz, 0, g_ddnatv_root, g_ddnatv_root_len);
    n = ddnatv_append(alt, altsz, n, dir, strlen(dir));
    ddnatv_append(alt, altsz, n, rest, strlen(rest));
    return pair;
}

// Whether postprocess_readlink() below can change a link's target of length target_len, read
// through linkpath: only a target that starts with the rootfs path (at least that long) or a relative
// one into /etc/alternatives (at least "../alternatives", 15 characters, from a directory next to it;
// any "../" under /etc/alternatives itself). lstat() of a link reads it only then, to report its
// rewritten length.
static int readlink_result_may_change(const char *linkpath, long long target_len) {
    if (g_ddnatv_root_len > 0 && target_len >= (long long)g_ddnatv_root_len) return 1;
    if (!linkpath || linkpath[0] != '/') return 0;
    if (strncmp(linkpath, "/etc/alternatives", 17) == 0) return target_len >= 2;
    return target_len >= 15;
}

// Helper for path normalization
static void normalize_path(char *path) {
    if (!path || !*path) return;
    int is_abs = (path[0] == '/');
    char *stack[128];
    int top = 0;

    char tmp[4096];
    strncpy(tmp, path, sizeof(tmp) - 1);
    tmp[sizeof(tmp) - 1] = '\0';

    char *saveptr = NULL;
    char *tok = strtok_r(tmp, "/", &saveptr);
    while (tok) {
        if (strcmp(tok, ".") == 0) {
            // ignore
        } else if (strcmp(tok, "..") == 0) {
            if (top > 0) top--;
        } else {
            if (top < 128) stack[top++] = tok;
        }
        tok = strtok_r(NULL, "/", &saveptr);
    }

    char *dst = path;
    if (is_abs) *dst++ = '/';
    for (int i = 0; i < top; i++) {
        size_t len = strlen(stack[i]);
        memcpy(dst, stack[i], len);
        dst += len;
        if (i + 1 < top) *dst++ = '/';
    }
    if (dst == path && is_abs) *dst++ = '/';
    *dst = '\0';
}

// /proc/self/fd/N, /proc/thread-self/fd/N and /proc/PID/fd/N: the real path of an open file. A program
// that finds a path this way (Bun and Zig programs do: their realpath() is an open and a readlink of
// this) goes on with system calls of its own, which the hook does not see, so a path inside the rootfs
// has to keep its real beginning there: "/home" for $DDNATV_ROOT/home is a path that does not exist
// for them ("ENOENT, realpath '/home'" in Kilo). It is what getcwd() answers, too.
static int is_proc_fd_link(const char *path) {
    if (!path || strncmp(path, "/proc/", 6) != 0) return 0;
    const char *p = path + 6;
    if (strncmp(p, "self/", 5) == 0) {
        p += 5;
    } else if (strncmp(p, "thread-self/", 12) == 0) {
        p += 12;
    } else {
        if (*p < '0' || *p > '9') return 0;
        while (*p >= '0' && *p <= '9') p++;
        if (*p != '/') return 0;
        p++;
    }
    // fd/N and nothing after it: a path beneath the link goes through it to somewhere else
    if (strncmp(p, "fd/", 3) != 0) return 0;
    p += 3;
    if (*p < '0' || *p > '9') return 0;
    while (*p >= '0' && *p <= '9') p++;
    return *p == '\0';
}

static int is_proc_cwd_link(const char *path) {
    if (!path || strncmp(path, "/proc/", 6) != 0) return 0;
    const char *p = path + 6;
    if (strncmp(p, "self/", 5) == 0) {
        p += 5;
    } else if (strncmp(p, "thread-self/", 12) == 0) {
        p += 12;
    } else {
        if (*p < '0' || *p > '9') return 0;
        while (*p >= '0' && *p <= '9') p++;
        if (*p != '/') return 0;
        p++;
    }
    return strcmp(p, "cwd") == 0;
}

static int is_rootfs_real_path(const char *path) {
    return path && g_ddnatv_root_len > 0 && is_path_prefix(path, g_ddnatv_root, g_ddnatv_root_len);
}

static int link_answers_in_kernel_form(const char *linkpath, const char *named) {
    return is_proc_fd_link(linkpath) || is_proc_cwd_link(linkpath) || is_rootfs_real_path(named);
}

// The guest path of a folder that a session mount puts outside the rootfs, for what the kernel
// reports as its real place (getcwd(), /proc/self/cwd and fd links). Wine found no DOS drive for
// Sekiro's folder on the SD card library ("starting in the Windows directory"), and the game quit.
// Rewrites buf[0..len) in place when the guest path fits in cap; returns the new length.
static size_t guest_path_of_mount_source(char *buf, size_t len, size_t cap, int *converted) {
    if (converted) *converted = 0;
    const struct ddnatv_bind *best = NULL;
    for (int i = 0; i < g_nbinds; i++) {
        const struct ddnatv_bind *b = &g_binds[i];
        if (b->identity || get_rootfs_subpath(b->src) != NULL || len < b->src_len) continue;
        if (memcmp(buf, b->src, b->src_len) != 0 || (len > b->src_len && buf[b->src_len] != '/')) continue;
        if (!best || b->src_len > best->src_len || (b->src_len == best->src_len && b->order < best->order)) best = b;
    }
    if (!best) return len;
    size_t rest = len - best->src_len;
    if (best->dst_len + rest + 1 > cap) return len;
    memmove(buf + best->dst_len, buf + best->src_len, rest);
    memcpy(buf, best->dst, best->dst_len);
    buf[best->dst_len + rest] = '\0';
    if (converted) *converted = 1;
    return best->dst_len + rest;
}

static char *guest_path_of_allocated_mount_source(char *res) {
    size_t len = strlen(res);
    char tmp[PATH_MAX];
    if (len >= sizeof(tmp)) return res;
    memcpy(tmp, res, len + 1);
    int converted = 0;
    size_t n = guest_path_of_mount_source(tmp, len, sizeof(tmp), &converted);
    if (!converted) return res;
    char *grown = realloc(res, n + 1);
    if (!grown) return res;
    memcpy(grown, tmp, n + 1);
    return grown;
}

static ssize_t postprocess_named_readlink(const char *linkpath, const char *named, char *buf, ssize_t ret, size_t bufsiz) {
    if (ret <= 0) return ret;
    if ((size_t)ret < bufsiz) {
        buf[ret] = '\0';
        ret = (ssize_t)link_root_guest_target(buf, (size_t)ret);
    }
    ret = (ssize_t)guest_path_of_mount_source(buf, (size_t)ret, bufsiz, NULL);

    // 1. Strip g_ddnatv_root if target starts with it
    if (g_ddnatv_root_len > 0 && !link_answers_in_kernel_form(linkpath, named)) {
        size_t rlen = g_ddnatv_root_len;
        if ((size_t)ret >= rlen && memcmp(buf, g_ddnatv_root, rlen) == 0 &&
            ((size_t)ret == rlen || buf[rlen] == '/')) {
            size_t new_len = ret - rlen;
            if (new_len == 0) {
                buf[0] = '/';
                return 1;
            } else {
                memmove(buf, buf + rlen, new_len);
                return (ssize_t)new_len;
            }
        }
    }

    // 2. Normalize relative alternatives links. The result can only start with /etc/alternatives
    // (or the link be in it) when "alternatives" is in the target or in the link's own path: the
    // normalized path is made of their components. Most relative links have neither (the ones of
    // /usr/lib and /usr/share/doc), and these skip the copies and the normalization, which were a
    // tenth of what "cp -a" of a tree of them cost.
    if (linkpath && linkpath[0] == '/' && (size_t)ret < PATH_MAX && ret >= 2 && buf[0] == '.' && buf[1] == '.' &&
        (memmem(buf, (size_t)ret, "alternatives", 12) != NULL || strstr(linkpath, "alternatives") != NULL)) {
        char link_copy[PATH_MAX];
        memcpy(link_copy, buf, ret);
        link_copy[ret] = '\0';

        if (strncmp(link_copy, "..", 2) == 0) {
            char parent[PATH_MAX];
            snprintf(parent, sizeof(parent), "%s", linkpath);
            char *last_slash = strrchr(parent, '/');
            if (last_slash) {
                if (last_slash == parent) {
                    *(last_slash + 1) = '\0';
                } else {
                    *last_slash = '\0';
                }
            }
            char combined[PATH_MAX * 2];
            snprintf(combined, sizeof(combined), "%s/%s", parent, link_copy);
            normalize_path(combined);

            if (strncmp(combined, "/etc/alternatives", 17) == 0 ||
                strncmp(linkpath, "/etc/alternatives", 17) == 0) {
                size_t clen = strlen(combined);
                if (clen <= bufsiz) {
                    memcpy(buf, combined, clen);
                    return (ssize_t)clen;
                }
            }
        }
    }

    return ret;
}

static ssize_t postprocess_readlink(const char *linkpath, char *buf, ssize_t ret, size_t bufsiz) {
    return postprocess_named_readlink(linkpath, linkpath, buf, ret, bufsiz);
}

// Android's SELinux label, which the xattr hooks keep away from Ubuntu programs.
static const char k_selinux_xattr[] = "security.selinux";

static int is_selinux_xattr(const char *name) {
    return name != NULL && strcmp(name, k_selinux_xattr) == 0;
}

// Removes "security.selinux" from a listxattr() result (NUL-separated names); returns the new length.
static ssize_t drop_selinux_xattr(char *list, ssize_t len) {
    if (!list || len <= 0) return len;
    ssize_t out = 0;
    ssize_t i = 0;
    while (i < len) {
        size_t name_len = strnlen(list + i, (size_t)(len - i));
        ssize_t entry = (ssize_t)name_len + 1;
        if (entry > len - i) entry = len - i;
        if (name_len != sizeof(k_selinux_xattr) - 1 || memcmp(list + i, k_selinux_xattr, name_len) != 0) {
            memmove(list + out, list + i, (size_t)entry);
            out += entry;
        }
        i += entry;
    }
    return out;
}

// Library directories of the rootfs, in the order ld.so searches them. ld.so tries every
// directory for every library, so the multiarch ones that hold nearly all libraries come first
// (as in glibc's own default order). Keep in sync with Environment.kt, 00-env.sh and su.sh.
static const char *const k_rootfs_lib_dirs[] = {
    "/lib/aarch64-linux-gnu", "/usr/lib/aarch64-linux-gnu",
    "/lib/arm-linux-gnueabihf", "/usr/lib/arm-linux-gnueabihf",
    "/lib", "/usr/lib", "/usr/local/lib",
    "/usr/lib/systemd", "/lib/systemd",
    "/usr/lib/aarch64-linux-gnu/systemd", "/lib/aarch64-linux-gnu/systemd",
    "/usr/lib/arm-linux-gnueabihf/systemd", "/lib/arm-linux-gnueabihf/systemd",
};

// Whether the ':'-separated list holds the directory dir[0..dir_len) as one of its entries.
static int lib_dir_list_has(const char *list, const char *dir, size_t dir_len) {
    if (!list) return 0;
    for (const char *p = list; *p;) {
        const char *end = strchr(p, ':');
        size_t len = end ? (size_t)(end - p) : strlen(p);
        if (len == dir_len && memcmp(p, dir, len) == 0) return 1;
        if (!end) break;
        p = end + 1;
    }
    return 0;
}

// Appends the rootfs library directories as a ':'-separated list (with a leading ':' when
// `separate` is set), leaving out those that `have` (a list too, or NULL) names already: the
// caller's LD_LIBRARY_PATH is usually this very list, and ld.so spends time on every directory of
// the list it is given, in every program that is started, and tries it again for each library that
// is not found. Returns the new length.
static size_t append_rootfs_lib_dirs_missing_from(char *out, size_t outsz, size_t used, int separate, const char *have) {
    for (size_t i = 0; i < sizeof(k_rootfs_lib_dirs) / sizeof(k_rootfs_lib_dirs[0]); i++) {
        // a Flatpak sandbox mounts /usr from its runtime
        char buf[PATH_MAX];
        const char *full = rewrite_path_in_root(k_rootfs_lib_dirs[i], buf, sizeof(buf));
        size_t n = strlen(full);
        if (have && have[0] != '\0' && lib_dir_list_has(have, full, n)) continue;
        // whole directories only: a cut-off one would be searched in the wrong place
        if (used + (separate ? 1 : 0) + n >= outsz) continue;
        if (separate) used = ddnatv_append(out, outsz, used, ":", 1);
        separate = 1;
        used = ddnatv_append(out, outsz, used, full, n);
    }
    return used;
}

#ifndef DDNATV_HOST_TEST
// Relative *at() calls. A program that walks a path one component at a time (systemd's chase(), used
// by libudev; fts) opens "/" and then "sys", "class", ... relative to the last descriptor, and those
// names never pass through rewrite_path(): "/" is the rootfs, whose own sys/ is empty, so the stand-ins
// mounted at /sys/class/hidraw and the host's /sys were out of reach. The directories on the way to a
// mount (every proper ancestor of a mount's guest path) are recorded by device and inode; a name given
// relative to one of them is joined to its guest path and mapped like an absolute one.
struct ddnatv_at_dir {
    unsigned long dev, ino;
    char *guest;
};
static struct ddnatv_at_dir *g_at_dirs = NULL;
static int g_n_at_dirs = 0;
static pthread_once_t g_at_once = PTHREAD_ONCE_INIT;

// own_place: for a mount at its own host path, whose names already lead there from an ancestor that is a host path too.
static void ddnatv_add_at_dir(const char *guest, int own_place) {
#if defined(__aarch64__)
    for (int i = 0; i < g_n_at_dirs; i++) if (strcmp(g_at_dirs[i].guest, guest) == 0) return;
    char buf[PATH_MAX];
    const char *host = rewrite_path_in_root(guest, buf, sizeof(buf));
    if (own_place && strcmp(host, guest) == 0) return;
    struct stat st;
    if (raw_fstatat(AT_FDCWD, host, &st, 0) != 0 || !S_ISDIR(st.st_mode)) return;
    struct ddnatv_at_dir *grown = realloc(g_at_dirs, sizeof(*grown) * (size_t)(g_n_at_dirs + 1));
    if (!grown) return;
    g_at_dirs = grown;
    g_at_dirs[g_n_at_dirs].dev = (unsigned long)st.st_dev;
    g_at_dirs[g_n_at_dirs].ino = (unsigned long)st.st_ino;
    g_at_dirs[g_n_at_dirs].guest = strdup(guest);
    if (g_at_dirs[g_n_at_dirs].guest) g_n_at_dirs++;
#else
    (void)guest;
    (void)own_place;
#endif
}

static void ddnatv_build_at_dirs(void) {
    if (g_nbinds == 0) return;
    ddnatv_add_at_dir("/", 0);
    for (int i = 0; i < g_nbinds; i++) {
        char guest[PATH_MAX];
        ddnatv_copy_cstr(guest, sizeof(guest), g_binds[i].dst);
        for (char *slash = strrchr(guest, '/'); slash && slash > guest; slash = strrchr(guest, '/')) {
            *slash = '\0';
            ddnatv_add_at_dir(guest, g_binds[i].identity);
        }
    }
}

#if defined(__aarch64__)
static int stays_in_plain_bind(const char *host, const char *rel) {
    if (get_rootfs_subpath(host)) return 0;
    struct ddnatv_bind *best = NULL;
    for (int i = 0; i < g_nbinds; i++) {
        struct ddnatv_bind *b = &g_binds[i];
        if (b->identity || !is_path_prefix(host, b->src, b->src_len)) continue;
        if (!best || b->src_len > best->src_len) best = b;
    }
    if (!best) return 0;
    for (int i = 0; i < g_nbinds; i++) {
        struct ddnatv_bind *cover = &g_binds[i];
        if (cover->identity || !is_path_prefix(host, cover->src, cover->src_len)) continue;
        for (int j = 0; j < g_nbinds; j++) {
            struct ddnatv_bind *b = &g_binds[j];
            if (j != i && b->dst_len >= cover->dst_len && is_path_prefix(b->dst, cover->dst, cover->dst_len))
                return 0;
        }
    }
    return !climbs_past_root(host + best->src_len, rel) && bind_holds_no_links(best);
}

static const char *map_card_link(int dirfd, const char *rel, char *buf, size_t size) {
    struct stat st;
    long found = raw_fstatat(dirfd, rel, &st, AT_SYMLINK_NOFOLLOW);
    if (found != -ENOTDIR && (found != 0 || !S_ISREG(st.st_mode) || st.st_size != CARD_LINK_SIZE)) return NULL;
    char link[32], host[PATH_MAX], dir_buf[PATH_MAX], guest[PATH_MAX];
    if (dirfd == AT_FDCWD) ddnatv_copy_cstr(link, sizeof(link), "/proc/self/cwd");
    else snprintf(link, sizeof(link), "/proc/self/fd/%d", dirfd);
    long n = raw_readlinkat(AT_FDCWD, link, host, sizeof(host) - 1);
    if (n <= 0) return NULL;
    host[n] = '\0';
    if (!on_marked_card(host) && !(real_place(dirfd, rel, guest, sizeof(guest)) && on_marked_card(guest))) {
        if ((size_t)snprintf(guest, sizeof(guest), "%s/%s", host, rel) >= sizeof(guest)) return NULL;
        if (!on_marked_card(guest)) return meet_card_link_through_links(guest, buf, size);
        const char *below = rewrite_path_in_root(guest, buf, size);
        if (below != buf) ddnatv_copy_cstr(buf, size, below);
        return buf;
    }
    const char *dir = guest_path_of_host_dir(host, dir_buf, sizeof(dir_buf));
    if (!dir) {
        if (!real_place(dirfd, rel, host, sizeof(host))) return NULL;
        char *name = strrchr(host, '/');
        *name = '\0';
        rel = name + 1;
        dir = guest_path_of_host_dir(host, dir_buf, sizeof(dir_buf));
        if (!dir) return NULL;
    }
    size_t used = ddnatv_append(guest, sizeof(guest), 0, dir, strlen(dir));
    used = ddnatv_append(guest, sizeof(guest), used, "/", 1);
    used = ddnatv_append(guest, sizeof(guest), used, rel, strlen(rel));
    if (used + 1 >= sizeof(guest)) return NULL;
    const char *mapped = rewrite_path_in_root(guest, buf, size);
    if (mapped != buf) ddnatv_copy_cstr(buf, size, mapped);
    return buf;
}

static const char *map_parent_walk(int dirfd, const char *rel, char *buf, size_t size) {
    char link[32], host[PATH_MAX], dir_buf[PATH_MAX], guest[PATH_MAX];
    if (dirfd == AT_FDCWD) ddnatv_copy_cstr(link, sizeof(link), "/proc/self/cwd");
    else snprintf(link, sizeof(link), "/proc/self/fd/%d", dirfd);
    long n = raw_readlinkat(AT_FDCWD, link, host, sizeof(host) - 1);
    if (n <= 0 || host[0] != '/') return NULL;
    host[n] = '\0';
    if (stays_in_plain_bind(host, rel)) return NULL;
    const char *dir = guest_path_of_host_dir(host, dir_buf, sizeof(dir_buf));
    if (!dir || strcmp(dir, host) == 0) return NULL;
    if (get_rootfs_subpath(host) && !climbs_past_root(dir, rel)) return NULL;
    size_t used = ddnatv_append(guest, sizeof(guest), 0, dir, strlen(dir));
    used = ddnatv_append(guest, sizeof(guest), used, "/", 1);
    used = ddnatv_append(guest, sizeof(guest), used, rel, strlen(rel));
    if (used + 1 >= sizeof(guest)) return NULL;
    const char *mapped = rewrite_path_in_root(guest, buf, size);
    if (mapped != buf) ddnatv_copy_cstr(buf, size, mapped);
    return buf;
}
#endif

// The absolute host path for `rel` given relative to `dirfd`, or NULL when the call needs no change.
static const char *map_at_impl(int dirfd, const char *rel, char *buf, size_t size, int lookup) {
#if defined(__aarch64__)
    if (!rel || rel[0] == '\0' || rel[0] == '/') return NULL;
#ifndef DDNATV_HOST_TEST
    const char *other = proc_root_at(dirfd, rel, buf, size);
    if (other) return other;
#endif
    if (card_links_exist()) {
        const char *card = map_card_link(dirfd, rel, buf, size);
        if (card) return card;
    }
    if (strstr(rel, "..")) {
        const char *walked = map_parent_walk(dirfd, rel, buf, size);
        if (walked || dirfd == AT_FDCWD) return walked;
    }
    if (dirfd == AT_FDCWD || g_nbinds == 0) return NULL;
    pthread_once(&g_at_once, ddnatv_build_at_dirs);
    if (g_n_at_dirs == 0) return NULL;
    struct stat st;
    if (raw_fstatat(dirfd, "", &st, AT_EMPTY_PATH) != 0) return NULL;
    for (int i = 0; i < g_n_at_dirs; i++) {
        if (g_at_dirs[i].ino != (unsigned long)st.st_ino || g_at_dirs[i].dev != (unsigned long)st.st_dev) continue;
        char guest[PATH_MAX];
        const char *base = g_at_dirs[i].guest;
        if (base[1] && climbs_past_root(base, rel)) return NULL;
        size_t base_len = strlen(base);
        size_t used = ddnatv_append(guest, sizeof(guest), 0, base, base_len);
        if (used > 1) used = ddnatv_append(guest, sizeof(guest), used, "/", 1);
        size_t len = strlen(rel);
        ddnatv_append(guest, sizeof(guest), used, rel, len);
        int fd = lookup && used + len < sizeof(guest) ? dirfd : -1;
        const char *mapped = rewrite_at_in_root(guest, buf, size, fd, base_len);
        if (!mapped) return NULL;
        if (mapped != buf) ddnatv_copy_cstr(buf, size, mapped);
        return buf;
    }
#else
    (void)dirfd; (void)rel; (void)buf; (void)size; (void)lookup;
#endif
    return NULL;
}

static long card_link_size(const char *host, char *target, size_t size) {
#if defined(__aarch64__)
    char place[PATH_MAX];
    if (card_links_exist() && host && strncmp(host, "/proc/", 6) == 0 && real_place(AT_FDCWD, host, place, sizeof(place))) host = place;
    long n = on_marked_card(host) ? read_card_link(host, target, size) : 0;
    if (n > 0) t_card_links_read++;
    return is_no_card_link(n) ? 0 : n;
#else
    (void)host; (void)target; (void)size;
    return 0;
#endif
}

static int is_card_link_at(int dirfd, const char *path) {
#if defined(__aarch64__)
    char host[PATH_MAX], target[PATH_MAX];
    if (!card_links_exist() || !path || !path[0]) return 0;
    if (path[0] != '/') path = real_place(dirfd, path, host, sizeof(host)) ? host : NULL;
    long n = path ? card_link_size(path, target, sizeof(target)) : 0;
    if (n < 0) errno = (int)-n;
    return n < 0 ? -1 : n > 0;
#else
    (void)dirfd; (void)path;
    return 0;
#endif
}

// The app keeps the contents of large files of the system, Steam and its runtimes in one folder of a card, each behind
// a link (CardPrograms.kt). Programs are to find files there: cp -a would copy such a link, and a change to one copy
// would then be a change to both.
static int is_card_file(const char *target) {
#if defined(__aarch64__)
    const struct ddnatv_bind *b = g_card_programs;
    return b && is_path_prefix(target, b->src, b->src_len) && target[b->src_len] == '/';
#else
    (void)target;
    return 0;
#endif
}

static int leads_to_card_file(int dirfd, const char *host, char target[PATH_MAX]) {
#if defined(__aarch64__)
    if (!host || !host[0] || !g_card_programs) return 0;
    long n = raw_readlinkat(dirfd, host, target, PATH_MAX - 1);
    if (n <= 0) return 0;
    target[n] = '\0';
    struct stat st; // the links in /proc/<pid>/fd lead to open files and are links to programs, too
    return is_card_file(target) && raw_fstatat(dirfd, host, &st, AT_SYMLINK_NOFOLLOW) == 0 &&
           (st.st_mode & 0777) == 0777 && st.st_size == n;
#else
    (void)dirfd; (void)host; (void)target;
    return 0;
#endif
}

static const char *rewrite_path(const char *path, char *buffer, size_t bufsize);

// Each look-up of a whole path on a card asks Android's media service about every folder on the way. A helper of the
// session's log writer keeps the folders with the app's files open and lists them by the hash of their path: through
// that, only the file itself is asked about. NULL when [host] leads to no file there. The caller tries the whole path after a failure.
static const char *near_card_file(const char *host, char near[PATH_MAX]) {
#if defined(__aarch64__)
    char at[PATH_MAX], next[PATH_MAX];
    if (!g_card_any || !host || host[0] != '/' || ddnatv_copy_cstr(at, sizeof(at), host) >= sizeof(at) - 1) return NULL;
    for (int links = 0; links < 5; links++) {
        if (strncmp(at, g_card_any->src, g_card_files_len) != 0 || at[g_card_files_len] != '/') {
            long n = raw_readlinkat(AT_FDCWD, at, next, sizeof(next) - 1);
            if (n <= 0 || next[0] != '/') return NULL;
            next[n] = '\0';
            strcpy(at, next);
            continue;
        }
        char *name = strrchr(at, '/');
        *name++ = '\0';
        static char list[PATH_MAX]; // the same for every thread that gets here first
        static int known;
        if (!__atomic_load_n(&known, __ATOMIC_ACQUIRE)) {
            char mapped[PATH_MAX];
            ddnatv_copy_cstr(list, sizeof(list), rewrite_path("/run/droiddeck/card", mapped, sizeof(mapped)));
            __atomic_store_n(&known, 1, __ATOMIC_RELEASE);
        }
        return (size_t)snprintf(near, PATH_MAX, "%s/%016llx/%s", list, (unsigned long long)ddnatv_hash(at), name) < PATH_MAX ? near : NULL;
    }
#else
    (void)host; (void)near;
#endif
    return NULL;
}

static int in_wine_prefix(const char *path) {
    return strstr(path, "/pfx/") || strstr(path, "/drive_c/") || strstr(path, "/dosdevices/");
}

// Whether a link of [size] bytes can be one of those, told without asking the kernel: Wine looks at each of the
// thousands of links in a prefix, over and over. The app names a file <up to 8 hex digits>-<name of the link>.
static int may_lead_to_card_file(const char *host, long long size) {
#if defined(__aarch64__)
    if (!g_card_programs || !host) return 0;
    const char *slash = strrchr(host, '/');
    long long digits = size - (long long)g_card_programs->src_len - 2 - (long long)strlen(slash ? slash + 1 : host);
    if (digits > 0 && digits <= 8) return 1;
    // A program renamed the link. Where a relative name is costs as much to ask as where the link leads.
    return host[0] == '/' ? !in_wine_prefix(host) : size > (long long)g_card_programs->src_len + 1;
#else
    (void)host; (void)size;
    return 0;
#endif
}

static void present_card_file(int dirfd, const char *host, struct stat *st) {
#if defined(__aarch64__)
    char target[PATH_MAX];
    struct stat file;
    if (st && S_ISLNK(st->st_mode) && may_lead_to_card_file(host, st->st_size) && leads_to_card_file(dirfd, host, target) && raw_fstatat(AT_FDCWD, target, &file, 0) == 0) *st = file;
#else
    (void)dirfd; (void)host; (void)st;
#endif
}

// Where the file is that [given] leads to when the kernel names its contents on the card
static int card_file_place(const char *given, char place[PATH_MAX]) {
#if defined(__aarch64__)
    char at[PATH_MAX], next[PATH_MAX];
    if (strlen(given) >= sizeof(at)) return 0;
    strcpy(at, given);
    for (int links = 0; links < 40; links++) {
        char *name = strrchr(at, '/');
        long n = name ? raw_readlinkat(AT_FDCWD, at, next, sizeof(next) - 1) : 0;
        if (n <= 0) return 0;
        next[n] = '\0';
        if (is_card_file(next)) {
            *name++ = '\0';
            if (!ddnatv_kernel_realpath(at[0] ? at : "/", place)) return 0;
            size_t len = strlen(place);
            if (len + strlen(name) + 2 > PATH_MAX) return 0;
            if (len > 1) place[len++] = '/';
            strcpy(place + len, name);
            return 1;
        }
        if (next[0] == '/') {
            strcpy(at, next);
        } else {
            if ((size_t)(name + 1 - at) + (size_t)n >= sizeof(at)) return 0;
            memcpy(name + 1, next, (size_t)n + 1);
        }
    }
#else
    (void)given; (void)place;
#endif
    return 0;
}

static int present_card_link(const char *host, struct stat *st) {
    if (!st || !S_ISREG(st->st_mode) || st->st_size != 4111) return 0;
    char target[PATH_MAX];
    long len = card_link_size(host, target, sizeof(target));
    if (len == 0 || len == -EACCES) return 0;
    if (len < 0) {
        errno = (int)-len;
        return -1;
    }
    st->st_mode = S_IFLNK | 0777;
    st->st_size = (off_t)len;
    return 0;
}

static int opens_last_link(int flags) {
    return (flags & O_NOFOLLOW) || (flags & (O_CREAT | O_EXCL | O_PATH)) == (O_CREAT | O_EXCL);
}

static int reads_last_link(int flags) {
    return !(flags & (O_ACCMODE | O_CREAT | O_TRUNC | O_NOFOLLOW | O_PATH));
}

static int refuses_card_link(const char *host, int flags) {
#if defined(__aarch64__)
    char target[PATH_MAX], place[PATH_MAX];
    if ((flags & O_PATH) || (flags & (O_CREAT | O_EXCL)) == (O_CREAT | O_EXCL)) return 0;
    if (card_links_exist() && host && strncmp(host, "/proc/", 6) == 0 && real_place(AT_FDCWD, host, place, sizeof(place))) host = place;
    if (!on_marked_card(host)) return 0;
    long n = read_card_link(host, target, sizeof(target));
    if (n == 0 || is_no_card_link(n)) return 0;
    errno = n > 0 ? ELOOP : (int)-n;
    return 1;
#else
    (void)host; (void)flags;
    return 0;
#endif
}

// The app keeps Proton's files on a card in one folder. A card has no file rights, so nothing else stops a program that
// replaces or removes a library in its prefix: Wine follows the links and would do it to the file that every prefix uses.
static const struct ddnatv_bind *proton_on_card(void) { return card_folder("/files/proton"); }

// For a path whose last link is not followed, as in unlink and rename
static int changes_proton_on_card(int dirfd, const char *host) {
#if defined(__aarch64__)
    char place[PATH_MAX];
    const struct ddnatv_bind *proton = proton_on_card();
    if (!proton || !host || !host[0] || !real_place(dirfd, host, place, sizeof(place))) return 0;
    if (!is_path_prefix(place, proton->src, proton->src_len)) return 0;
    errno = EACCES;
    return 1;
#else
    (void)dirfd; (void)host;
    return 0;
#endif
}

static int may_write(int flags) {
    return !(flags & O_PATH) && ((flags & O_ACCMODE) != O_RDONLY || (flags & (O_TRUNC | O_CREAT)));
}

static int writes_proton_on_card(int dirfd, const char *host, int flags) {
#if defined(__aarch64__)
    const struct ddnatv_bind *proton = may_write(flags) ? proton_on_card() : NULL;
    if (!proton || !host || !host[0]) return 0;
    char place[PATH_MAX], next[PATH_MAX];
    struct stat st;
    int follows = !(flags & O_NOFOLLOW) && (flags & (O_CREAT | O_EXCL)) != (O_CREAT | O_EXCL);
    for (int links = 0; links < 40 && real_place(dirfd, host, place, sizeof(place)); links++) {
        if (is_path_prefix(place, proton->src, proton->src_len)) {
            int only_reads = (flags & O_ACCMODE) == O_RDONLY && !(flags & O_TRUNC);
            if (only_reads && raw_fstatat(AT_FDCWD, place, &st, 0) == 0) return 0;
            errno = EACCES;
            return 1;
        }
        long n = follows ? raw_readlinkat(AT_FDCWD, place, next, sizeof(next) - 1) : 0;
        if (n <= 0) return 0;
        next[n] = '\0';
        if (next[0] != '/') {
            char *name = strrchr(place, '/') + 1;
            if ((size_t)(name - place) + (size_t)n >= sizeof(place)) return 0;
            memmove(next + (name - place), next, (size_t)n + 1);
            memcpy(next, place, (size_t)(name - place));
        }
        dirfd = AT_FDCWD;
        host = next;
    }
    return 0;
#else
    (void)dirfd; (void)host; (void)flags;
    return 0;
#endif
}

#if defined(__aarch64__)
static int leads_off_cards(const char *host) {
    struct ddnatv_bind *b = bind_of_source(host);
    if (on_marked_card(host) || (b && !__atomic_load_n(&b->links, __ATOMIC_RELAXED))) return 0;
    size_t len = strlen(host), at = b ? b->src_len : 0;
    if (!b && g_ddnatv_root_len > 0 && is_path_prefix(host, g_ddnatv_root, g_ddnatv_root_len)) at = g_ddnatv_root_len;
    if (len >= PATH_MAX) return 0;
    char prefix[PATH_MAX], target[2];
    for (size_t i = at + 1; i <= len; i++) {
        if (i < len && host[i] != '/') continue;
        memcpy(prefix, host, i);
        prefix[i] = '\0';
        if (raw_readlinkat(AT_FDCWD, prefix, target, sizeof(target)) != -EINVAL) return 0;
    }
    return 1;
}

static int leads_off_cards_from(int dirfd, const char *path) {
    char link[32], place[PATH_MAX];
    if (path[0] == '/' || strstr(path, "..")) return 0;
    if (dirfd == AT_FDCWD) ddnatv_copy_cstr(link, sizeof(link), "/proc/self/cwd");
    else snprintf(link, sizeof(link), "/proc/self/fd/%d", dirfd);
    long n = raw_readlinkat(AT_FDCWD, link, place, sizeof(place) - 1);
    if (n <= 0 || place[0] != '/' || (size_t)n + strlen(path) + 2 > sizeof(place)) return 0;
    place[n] = '/';
    ddnatv_copy_cstr(place + n + 1, sizeof(place) - (size_t)n - 1, path);
    return leads_off_cards(place);
}
#endif

static int would_empty_card_link(const char *host) {
#if defined(__aarch64__)
    struct stat st;
    if (!card_links_exist() || raw_fstatat(AT_FDCWD, host, &st, 0) != 0 || !S_ISREG(st.st_mode) || st.st_size != CARD_LINK_SIZE) return 0;
    char real[PATH_MAX], data[sizeof(card_link_magic)];
    if (real_path_of(host, real, sizeof(real)) ? !on_marked_card(real) : leads_off_cards(host)) return 0;
    long fd = raw_open_read(host);
    long n = fd < 0 ? fd : raw_read_fd(fd, data, sizeof(data));
    if (fd >= 0) raw_close_fd(fd);
    if (n >= 0 && (n != sizeof(data) || memcmp(data, card_link_magic, sizeof(data)) != 0)) return 0;
    errno = n < 0 ? (int)-n : ELOOP;
    return 1;
#else
    (void)host;
    return 0;
#endif
}

static int symlink_on_card(const char *target, int dirfd, const char *link) {
#if defined(__aarch64__)
    return make_card_link(target, dirfd, link);
#else
    (void)target; (void)dirfd; (void)link;
    return 0;
#endif
}

static int can_rename(int from_fd, const char *from, int to_fd, const char *to, int exchange) {
#if defined(__aarch64__)
    if (changes_proton_on_card(from_fd, from) || changes_proton_on_card(to_fd, to)) return 0;
    return card_links_can_move(from_fd, from, to_fd, to) && (!exchange || card_links_can_move(to_fd, to, from_fd, from));
#else
    (void)from_fd; (void)from; (void)to_fd; (void)to; (void)exchange;
    return 1;
#endif
}

static const char *map_at(int dirfd, const char *rel, char *buf, size_t size) {
    return map_at_impl(dirfd, rel, buf, size, 0);
}

#define DDNATV_AT_REMAP_IMPL(dirfd, pathname, buf, lookup)                        \
    char buf[PATH_MAX];                                                           \
    if (map_at_impl((dirfd), (pathname), buf, sizeof(buf), (lookup))) {           \
        (dirfd) = AT_FDCWD;                                                       \
        (pathname) = buf;                                                         \
    }
#define DDNATV_AT_REMAP_NAMED(dirfd, pathname, buf) DDNATV_AT_REMAP_IMPL(dirfd, pathname, buf, 0)
#define DDNATV_AT_LOOKUP(dirfd, pathname, lookup) DDNATV_AT_REMAP_IMPL(dirfd, pathname, ddnatv_at_buf, lookup)
#define DDNATV_AT_REMAP(dirfd, pathname) DDNATV_AT_REMAP_NAMED(dirfd, pathname, ddnatv_at_buf)
#endif /* !DDNATV_HOST_TEST */
