// The system call layer, part of libddexec.so (included by ddexec.c).
//
// The hook wraps C library functions, so it misses what makes its system calls itself: FEX, Go and static
// programs, a C library other than glibc. With the layer on, a seccomp filter traps those calls and they are
// answered here: by the hook where the program has it, else by the code Go programs already use (gosys.c).
//
// Runs in a signal handler of any program: no C library, no thread-local storage, and x28 is left alone
// because Go's signal handler expects its goroutine there.

#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <linux/prctl.h>

#include "layer_abi.h"
#include "../gosys/gosys_abi.h"

#define ARRAY(a) (sizeof(a) / sizeof((a)[0]))
#define SIGSYS_BIT (1ul << 30)

struct layer_uctx {
    uint64_t flags, link;
    uint64_t ss_sp;
    int32_t ss_flags, pad;
    uint64_t ss_size;
    uint64_t sigmask;
    uint8_t unused[120];
    uint64_t pad2;
    uint64_t fault;
    uint64_t x[31];
    uint64_t sp, pc, pstate;
};
_Static_assert(offsetof(struct layer_uctx, x) == 184, "the kernel's struct sigcontext");

struct layer_siginfo {
    int32_t signo, error, code, pad;
    uint64_t call_addr;
    int32_t nr;
    uint32_t arch;
};

struct layer_action {
    uint64_t handler, flags, restorer, mask;
};

static struct ddl_shared layer_shared __attribute__((section(".ddl_shared"), aligned(16)));
static struct gosys_hdr layer_hdr;
static char layer_binds[16384];       // DDNATV_BINDS, "source:target|..."
static char layer_exe[4096];          // this file, which starts every program
static char layer_program[4096];
static int layer_filtered;
static int layer_android;             // an Android program: its paths are its own
static int layer_libc_trusted;        // the hook is there, so its C library may call the kernel
static int layer_libc_placed;
static unsigned layer_slots;
static int layer_own, layer_own_fd;    // a library for the window that ld.so has opened and not mapped yet
static uint32_t layer_dummy_count;
static uint64_t layer_string_max = 32 * 4096; // the longest argument the kernel takes: 32 pages
static int layer_as_app;              // DDNATV_USER=app: the ids are the app's, not root's

#define DDL_LAYER
static long layer_exec(const char *path, char *const argv[], char *const envp[]);
#define slen gosys_slen
#include "../gosys/gosys.c"
#undef slen

static const char *const layer_linker = "/system/bin/linker64";

static int layer_ends_with(const char *s, i64 n, const char *end) {
    i64 e = (i64)slen(end);
    if (n < e) return 0;
    for (i64 i = 0; i < e; i++)
        if (s[n - e + i] != end[i]) return 0;
    return 1;
}

// ---- Stacks -------------------------------------------------------------------------------
// A trapped call may come from a goroutine's few kilobytes, so it gets a stack of the layer's. It is large
// because a handler of the program's runs on it when its signal comes during the call. Its owner
// word is not 0 while it is in use. A vfork child's execve() never comes back to clear it: the kernel does,
// as the child's clear_child_tid.

#define NSTACK 256
#define NSTACK_STATIC 4
#define LAYER_STACK (1024 * 1024ul)
static uint8_t layer_stacks[NSTACK_STATIC][LAYER_STACK] __attribute__((aligned(16384)));
static uint8_t *layer_more[NSTACK];
static int32_t layer_owner[NSTACK];
static uint64_t layer_came_from[NSTACK]; // the stack each one's call was made on
static uint32_t layer_pid;

__attribute__((used)) void *layer_stack_get(int32_t **owner) {
    for (;;) {
        for (int i = 0; i < NSTACK; i++) {
            int32_t none = 0;
            if (__atomic_load_n(&layer_owner[i], __ATOMIC_RELAXED) != 0 ||
                !__atomic_compare_exchange_n(&layer_owner[i], &none, 1, 0, __ATOMIC_ACQUIRE, __ATOMIC_RELAXED))
                continue;
            uint8_t *stack = i < NSTACK_STATIC ? layer_stacks[i] : layer_more[i];
            if (!stack) {
                i64 r = sc(NR_MMAP, 0, LAYER_STACK, PROT_READ_WRITE, MAP_PRIVATE_ANONYMOUS, -1, 0);
                if (r < 0 && r > -4096) {
                    __atomic_store_n(&layer_owner[i], 0, __ATOMIC_RELEASE);
                    break;
                }
                stack = layer_more[i] = (uint8_t *)r;
            }
            *owner = &layer_owner[i];
            return stack + LAYER_STACK;
        }
        sc(NR_SCHED_YIELD, 0, 0, 0, 0, 0, 0);
    }
}

__attribute__((used)) void layer_stack_put(int32_t *owner) { __atomic_store_n(owner, 0, __ATOMIC_RELEASE); }

static int32_t *layer_owner_of(uint64_t sp) {
    for (int i = 0; i < NSTACK; i++) {
        uint64_t s = (uint64_t)(i < NSTACK_STATIC ? layer_stacks[i] : layer_more[i]);
        if (s && sp > s && sp <= s + LAYER_STACK) return &layer_owner[i];
    }
    return 0;
}

static int32_t *layer_my_owner(void) {
    uint64_t sp;
    __asm__("mov %0, sp" : "=r"(sp));
    return layer_owner_of(sp);
}

// The parent's other threads do not exist in the child, but the stacks they had still look taken.
static void layer_forked(void) {
    int32_t *mine = layer_my_owner();
    for (int i = 0; i < NSTACK; i++)
        if (&layer_owner[i] != mine) layer_owner[i] = 0;
    layer_pid = (uint32_t)sc(172, 0, 0, 0, 0, 0, 0);
}

// An Android program's calls go to the kernel as they are, so they are answered on the program's own stack. Bionic
// Wine tells by the stack whether a signal came during a system call. Starting a program needs the room of ours.
__attribute__((used)) int layer_stays(const struct layer_siginfo *si) {
    return layer_android && si->nr != 221 /* execve */ && si->nr != 281 /* execveat */;
}

// A program may write the mask it returns to into the frame of its signal (FEX does), and with SIGSYS in it the
// next trapped call would end the process. So rt_sigreturn is trapped too: the bit goes, and the call is made
// again from here on the program's own frame. The handler makes its own rt_sigreturn, which must not be trapped.
#define LAYER_STR_(x) #x
#define LAYER_STR(x) LAYER_STR_(x)
#define FRAME_SP 432   // struct layer_uctx's sp
#define FRAME_MASK 168 // the mask in a signal's frame: struct siginfo, then struct layer_uctx's sigmask
_Static_assert(offsetof(struct layer_uctx, sp) == FRAME_SP && 128 + offsetof(struct layer_uctx, sigmask) == FRAME_MASK, "a signal's frame");
_Static_assert(offsetof(struct layer_siginfo, error) == 4 && offsetof(struct layer_siginfo, nr) == 24 && DDL_TRAP == 0x6464, "a trapped call");
__asm__(".text\n"
        ".type layer_entry, %function\n"
        "layer_entry:\n"
        "  ldr w9, [x1, #24]\n"
        "  cmp w9, #139\n"
        "  b.ne 1f\n"
        "  ldr w9, [x1, #4]\n"
        "  mov w10, #0x6464\n"
        "  cmp w9, w10\n"
        "  b.ne 1f\n"
        "  ldr x9, [x2, #" LAYER_STR(FRAME_SP) "]\n"
        "  ldr x10, [x9, #" LAYER_STR(FRAME_MASK) "]\n"
        "  and x10, x10, #0xffffffffbfffffff\n"
        "  str x10, [x9, #" LAYER_STR(FRAME_MASK) "]\n"
        "  mov sp, x9\n"
        "layer_leave:\n"
        "  mov x8, #139\n"
        "  svc #0\n"
        "  brk #0\n"
        "1:\n"
        "  stp x29, x30, [sp, #-48]!\n"
        "  stp x19, x20, [sp, #16]\n"
        "  stp x21, x22, [sp, #32]\n"
        "  mov x29, sp\n"
        "  mov w19, w0\n"
        "  mov x20, x1\n"
        "  mov x21, x2\n"
        "  mov x0, x1\n"
        "  bl layer_stays\n"
        "  cbz w0, 2f\n"
        "  mov w0, w19\n"
        "  mov x1, x20\n"
        "  mov x2, x21\n"
        "  bl layer_sigsys\n"
        "  add sp, x29, #48\n"
        "  b layer_leave\n"
        "2:\n"
        "  sub sp, sp, #16\n"
        "  mov x0, sp\n"
        "  bl layer_stack_get\n"
        "  ldr x22, [sp]\n"
        "  mov sp, x0\n"
        "  mov w0, w19\n"
        "  mov x1, x20\n"
        "  mov x2, x21\n"
        "  bl layer_sigsys\n"
        "  mov sp, x29\n"
        "  mov x0, x22\n"
        "  bl layer_stack_put\n"
        "  add sp, x29, #48\n"
        "  b layer_leave\n"
        ".size layer_entry, . - layer_entry\n");
extern void layer_entry(int, void *, void *);
extern void layer_leave(void);

// ---- Starting programs ----------------------------------------------------------------------
// The filter outlives execve() and the handler does not, so every 64-bit ARM program has to start in this
// file, Android's own too: a program the kernel started would die at its first trapped call.

static i64 layer_exec_raw(const char *path, char *const argv[], char *const envp[]) {
    return sc(NR_EXECVE, (i64)path, (i64)argv, (i64)envp, 0, 0, 0);
}

#define LAYER_ARGS 4096

static int layer_reads(const char *path, char *buf, u64 size, i64 *got) {
    i64 fd = sc(NR_OPENAT, AT_FDCWD, (i64)path, 02004000, 0, 0, 0);
    if (fd < 0) return (int)fd;
    *got = sc(NR_READ, fd, (i64)buf, (i64)size - 1, 0, 0, 0);
    sc(NR_CLOSE, fd, 0, 0, 0, 0, 0);
    if (*got < 0) return (int)*got;
    buf[*got] = '\0';
    return (int)sc(NR_FACCESSAT, AT_FDCWD, (i64)path, 1, 0, 0, 0);
}

// The program's interpreter, when its name is among the first bytes (where every linker puts it).
static const char *layer_interp(const char *head, i64 got) {
    u64 at = rd(head + 32, 4);
    u32 count = rd(head + 56, 2);
    for (u32 i = 0; i < count && at + 56 <= (u64)got; i++, at += 56) {
        if (rd(head + at, 4) != 3) continue;
        u64 name = rd(head + at + 8, 4);
        return name < (u64)got ? head + name : 0;
    }
    return 0;
}

// Where the rootfs is and what is bound into it stay known to a program that is started with an environment of its own
static long layer_exec_loader(const char *loader, char *const argv[], char *const envp[]) {
    char root[sizeof(layer_hdr.root) + 13], binds[sizeof(layer_binds) + 14];
    u64 count = 0, n = 0;
    while (envp && envp[count]) count++;
    if (count > LAYER_ARGS) return layer_exec_raw(loader, argv, envp);
    char *env[count + 4];
    for (; n < count; n++) env[n] = envp[n];
    env[n] = 0;
    const char *given = env_get(env, "DDNATV_ROOT");
    // Another rootfs has binds and a user of its own
    if (layer_hdr.root_len && (!given || (slen(given) == layer_hdr.root_len && pre(given, layer_hdr.root, layer_hdr.root_len)))) {
        int has_binds = env_get(env, "DDNATV_BINDS") != 0, has_user = env_get(env, "DDNATV_USER") != 0;
        if (!given) {
            mcopy(root, "DDNATV_ROOT=", 12);
            mcopy(root + 12, layer_hdr.root, layer_hdr.root_len + 1);
            env[n++] = root;
        }
        if (layer_binds[0] && !has_binds) {
            mcopy(binds, "DDNATV_BINDS=", 13);
            mcopy(binds + 13, layer_binds, slen(layer_binds) + 1);
            env[n++] = binds;
        }
        if (layer_as_app && !has_user) env[n++] = "DDNATV_USER=app";
        env[n] = 0;
    }
    return layer_exec_raw(loader, argv, env);
}

static long layer_exec_at(const char *path, char *const argv[], char *const envp[], int depth) {
    char head[2048];
    i64 got = 0;
    if (!layer_exe[0]) return layer_exec_raw(path, argv, envp);
    if (is_exec_loader(path, (i64)slen(path))) return layer_exec_loader(path, argv, envp);
    int r = layer_reads(path, head, sizeof(head), &got);
    if (r < 0) return r;
    u64 argc = 0, k = 0;
    while (argv && argv[argc]) argc++;
    if (argc + 6 > LAYER_ARGS) return -7;
    char *v[argc + 6];
    if (head[0] == '#' && head[1] == '!') {
        char *p = head + 2;
        while (*p == ' ' || *p == '\t') p++;
        char *interp = p, *arg = 0;
        while (*p && *p != ' ' && *p != '\t' && *p != '\n') p++;
        if (p == interp || !*p || depth > 3) return ERR_NOEXEC;
        if (*p != '\n') {
            *p++ = '\0';
            while (*p == ' ' || *p == '\t') p++;
            arg = p;
            while (*p && *p != '\n') p++;
            while (p > arg && (p[-1] == ' ' || p[-1] == '\t')) p--;
        }
        *p = '\0';
        v[k++] = interp;
        if (arg && *arg) v[k++] = arg;
        v[k++] = (char *)path;
        for (u64 a = 1; a < argc; a++) v[k++] = argv[a];
        v[k] = 0;
        return layer_exec_at(interp, v, envp, depth + 1);
    }
    // A 32-bit program makes its calls by another table, which the filter lets through
    if (got < 64 || head[0] != 127 || head[1] != 'E' || head[2] != 'L' || head[3] != 'F' || head[4] != 2 || (u8)head[18] != 183)
        return layer_exec_raw(path, argv, envp);
    const char *interp = layer_interp(head, got);
    // Bionic Wine tries its static preloader first and its loader when Android refuses that one. Started from here, the
    // preloader maps Android's linker itself, which then aborts because it does not find the program in /proc/self/exe.
    if (!interp && layer_android && (layer_ends_with(path, (i64)slen(path), "/wine-preloader") || layer_ends_with(path, (i64)slen(path), "/wine64-preloader")))
        return ERR_ACCES;
    v[k++] = layer_exe;
    int android = interp && layer_ends_with(interp, (i64)slen(interp), "/linker64");
    if (android) {
        // Android's linker looks the program up in /proc/self/exe unless it is told
        v[k++] = (char *)layer_linker;
        v[k++] = (char *)layer_linker;
        v[k++] = (char *)path;
    } else {
        v[k++] = (char *)path;
        v[k++] = argc ? argv[0] : (char *)path;
    }
    for (u64 a = 1; a < argc; a++) v[k++] = argv[a];
    v[k] = 0;
    return android ? layer_exec_raw(layer_exe, v, envp) : layer_exec_loader(layer_exe, v, envp);
}

static long layer_exec(const char *path, char *const argv[], char *const envp[]) { return layer_exec_at(path, argv, envp, 0); }

// ---- Answering a call -----------------------------------------------------------------------

static i64 layer_masked(i64 nr, u64 *a, int arg) {
    u64 mask;
    if (!a[arg]) return sc(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
    if (nr == 72) { // pselect6: a pointer to the mask and its size
        u64 pack[2] = { ((u64 *)a[arg])[0], ((u64 *)a[arg])[1] };
        if (!pack[0]) return sc(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
        mask = *(u64 *)pack[0] & ~SIGSYS_BIT;
        pack[0] = (u64)&mask;
        a[arg] = (u64)pack;
        return sc(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
    }
    mask = *(u64 *)a[arg] & ~SIGSYS_BIT;
    a[arg] = (u64)&mask;
    return sc(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
}

static i64 layer_sigaction(u64 *a) {
    struct layer_action act;
    if (!a[1] || a[3] != 8) return sc(134, a[0], a[1], a[2], a[3], 0, 0);
    act = *(struct layer_action *)a[1];
    act.mask &= ~SIGSYS_BIT;
    a[1] = (u64)&act;
    return sc(134, a[0], a[1], a[2], a[3], 0, 0);
}

static i64 layer_clone(struct layer_uctx *u, u64 *a) {
    // The child leaves this handler like the parent, on the stack it asked for
    i64 r = sc(220, a[0], 0, a[2], a[3], a[4], 0);
    if (r == 0) {
        layer_forked();
        if (a[1]) u->sp = a[1];
    }
    return r;
}

static i64 layer_builtin(i64 nr, u64 *a);

static void layer_fd_link(char *out, u64 fd) {
    char digits[12];
    int n = 0;
    do digits[n++] = (char)('0' + fd % 10); while (fd /= 10);
    mcopy(out, "/proc/self/fd/", 14);
    for (out += 14; n;) *out++ = digits[--n];
    *out = 0;
}

#include "card_code.c"

// The kernel would start the program itself, past libddexec.so, so a program given by a descriptor is started by its name.
static i64 layer_execveat(u64 *a) {
    const char *path = (const char *)a[1];
    uint32_t flags = (uint32_t)a[4];
    char full[SLOT_PATH_CAP], one;
    if (flags & ~0x1100u) return -22; // AT_EMPTY_PATH, AT_SYMLINK_NOFOLLOW
    if (!path) return -14;
    if (!path[0] && !(flags & 0x1000)) return ERR_NOENT;
    if (flags & 0x100 || !path[0]) { // a descriptor of a link is never followed
        u64 link[6] = { a[0], a[1], (u64)&one, 1, 0, 0 };
        if (layer_builtin(NR_READLINKAT, link) > 0) return -40;
    }
    i64 kept = -1;
    if (path[0] != '/' && (int)a[0] != AT_FDCWD) {
        char fd[32];
        layer_fd_link(fd, (uint32_t)a[0]);
        i64 n = sc(NR_READLINKAT, AT_FDCWD, (i64)fd, (i64)full, sizeof(full) - 1, 0, 0);
        if (n <= 0) return -9;
        full[n] = 0;
        if (path[0]) {
            u64 len = slen(path);
            if ((u64)n + len + 2 > sizeof(full)) return -36;
            full[n] = '/';
            mcopy(full + n + 1, path, len + 1);
        } else if (full[0] != '/' || pre(full, "/memfd:", 7) || layer_ends_with(full, n, " (deleted)")) {
            kept = sc(25, (i64)a[0], 0, 0, 0, 0, 0); // it has no name: a copy that stays open when the program starts
            if (kept < 0) return kept;
            layer_fd_link(full, (u64)kept);
        }
        path = full;
    } else if (!path[0]) return ERR_ACCES; // the working directory
    u64 b[6] = { (u64)path, a[2], a[3], 0, 0, 0 };
    i64 r = layer_builtin(NR_EXECVE, b);
    if (kept >= 0) sc(NR_CLOSE, kept, 0, 0, 0, 0, 0);
    return r;
}

__attribute__((noinline)) static i64 layer_guest(i64 nr, u64 *a) {
    struct layer_slot room;
    return handle(&layer_hdr, &room.held, nr, a[0], a[1], a[2], a[3], a[4], a[5]);
}

static i64 layer_builtin(i64 nr, u64 *a) {
    if (nr == NR_EXECVE && layer_android) return layer_exec((const char *)a[0], (char *const *)a[1], (char *const *)a[2]);
    if (nr == 281) return layer_execveat(a);
    i64 r;
    if (blocked_call(nr, &r)) return r;
    if (layer_android || !layer_hdr.root_len || (layer_as_app && ((nr >= 143 && nr <= 159) || (nr >= 174 && nr <= 177)))) {
        if (nr == NR_EXECVE) return layer_exec((const char *)a[0], (char *const *)a[1], (char *const *)a[2]);
        return sc(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
    }
    return layer_guest(nr, a);
}

// The C library's own calls have to come from inside the window, or the hook's would be trapped again in the
// handler that makes them; so have those of the preloads that go past the hook on purpose (inline svc). ld.so
// gives each its place as it maps it. 2 for the C library itself, 1 for the others, 0 for what stays outside.
static int layer_is_own(const char *path) {
    static const char *const others[] = {"libpthread.so.0", "librt.so.1", "libpthread-2.", "librt-2.",
                                         "libddnatv-hook.so", "libddsession.so", "libddaudit.so", 0};
    const char *name = base_name(path);
    if (seq(name, "libc.so.6") || starts_with(name, "libc-2.")) return 2; // the second before glibc 2.34
    for (int i = 0; others[i]; i++)
        if (starts_with(name, others[i])) return 1;
    return 0;
}

static i64 layer_ldso_open(i64 nr, u64 *a) {
    i64 fd = layer_builtin(nr, a);
    layer_own = fd >= 0 && layer_libc_trusted ? layer_is_own((const char *)a[1]) : 0;
    layer_own_fd = (int)fd;
    return fd;
}

static i64 layer_ldso_mmap(u64 *a) {
    // The file itself, or the room ld.so looks for an aligned address in when the file asks for more than a page
    if (!a[0] && layer_own && ((int)a[4] == layer_own_fd || ((int)a[4] < 0 && a[2] == 0))) {
        int libc = layer_own == 2;
        layer_own = 0;
        unsigned slot = __atomic_fetch_add(&layer_slots, 1, __ATOMIC_RELAXED);
        if (slot < DDL_LIBC_SLOTS && a[1] <= DDL_LIBC_SLOT) {
            i64 r = layer_map(DDL_LIBC + slot * DDL_LIBC_SLOT, a[1], a[2], a[3] | 0x100000, (int)a[4], a[5]);
            if (r > 0) {
                if (libc) layer_libc_placed = 1;
                return r;
            }
        }
        if (libc) layer_libc_trusted = 0;
    }
    return layer_map(a[0], a[1], a[2], a[3], (int)a[4], a[5]);
}

// Which arguments of a call are read here before the kernel sees them, one bit each.
static unsigned layer_pointers(i64 nr) {
    switch (nr) {
    case 5: case 6: case 8: case 9: case 11: case 12: case 14: case 15: // the xattr calls
    case 43: case 45: case 49: case 51: case 133: case NR_EXECVE: return 1 << 0;
    case 27: case 33: case 34: case 35: case 48: case 53: case 54: case NR_OPENAT: case 78: case 79: case 88:
    case 134: case 135: case 200: case 203: case 211: case 264: case 281: case 291: case 437: case 439: case 452:
        return 1 << 1;
    case 36: return 1 << 0 | 1 << 2;          // symlinkat
    case 37: case 38: case 276: return 1 << 1 | 1 << 3; // linkat, renameat, renameat2
    case 73: return 1 << 3;
    case 22: case 206: case 441: return 1 << 4;
    case 72: return 1 << 5;
    }
    return 0;
}

// rt_sigprocmask reads the mask before it looks at what to do with it: EFAULT, or EINVAL for the bad `how`.
// `page` is the last one that was found readable.
static int layer_page_ok(u64 *page, u64 p) {
    p &= ~4095ul;
    if (p && p == *page) return 1;
    if (!p || sc(135, -1, (i64)p, 0, 8, 0, 0) == -14) return 0;
    *page = p;
    return 1;
}

static int layer_range_ok(u64 *page, u64 p, u64 size) { return layer_page_ok(page, p) && layer_page_ok(page, p + size - 1); }

// Whether a string can be read and ends before `cap`
static int layer_string_ok(u64 *page, u64 p, u64 cap) {
    for (u64 i = 0; i < cap; i++) {
        if ((!i || !((p + i) & 4095)) && !layer_page_ok(page, p + i)) return 0;
        if (!*(const char *)(p + i)) return 1;
    }
    return 0;
}

// argv or envp
static int layer_list_ok(u64 list) {
    u64 page = 0, text = 0;
    if (!list) return 1;
    for (;; list += 8) {
        if (!layer_range_ok(&page, list, 8)) return 0;
        u64 p = *(const u64 *)list;
        if (!p) return 1;
        if (!layer_string_ok(&text, p, layer_string_max)) return 0;
    }
}

// Whether everything that is read here before the kernel sees it can be read
static int layer_can_read(i64 nr, const u64 *a, unsigned pointers) {
    u64 page = 0, size;
    switch (nr) {
    case 72: {
        if (!layer_range_ok(&page, a[5], 16)) return 0;
        u64 mask = *(const u64 *)a[5];
        return !mask || layer_range_ok(&page, mask, 8);
    }
    case 73: return layer_range_ok(&page, a[3], 8);
    case 22: case 441: return layer_range_ok(&page, a[4], 8);
    case 133: return layer_range_ok(&page, a[0], 8);
    case 135: return layer_range_ok(&page, a[1], 8);
    case 134: return layer_range_ok(&page, a[1], sizeof(struct layer_action));
    case 200: case 203: return a[2] - 1 >= 128 || layer_range_ok(&page, a[1], a[2]);
    case 206: return a[5] - 1 >= 128 || layer_range_ok(&page, a[4], a[5]);
    case 211:
        if (!layer_range_ok(&page, a[1], 56)) return 0;
        size = *(const uint32_t *)(a[1] + 8);
        return !*(const u64 *)a[1] || size - 1 >= 128 || layer_range_ok(&page, *(const u64 *)a[1], size);
    case NR_EXECVE: return layer_string_ok(&page, a[0], SLOT_PATH_CAP) && layer_list_ok(a[1]) && layer_list_ok(a[2]);
    case 281: return layer_string_ok(&page, a[1], SLOT_PATH_CAP) && layer_list_ok(a[2]) && layer_list_ok(a[3]);
    }
    for (int i = 0; pointers >> i; i++)
        if ((pointers >> i & 1) && !layer_string_ok(&page, a[i], SLOT_PATH_CAP)) return 0;
    return 1;
}

static i64 layer_answer(struct layer_uctx *u, i64 nr, u64 *a, int32_t *owner) {
    // What this could not read, the kernel cannot either: it has the error (or a meaning for NULL)
    unsigned pointers = layer_pointers(nr);
    for (int i = 0; pointers >> i; i++)
        if ((pointers >> i & 1) && !a[i]) return sc(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
    if (pointers && !layer_can_read(nr, a, pointers)) return sc(nr, a[0], a[1], a[2], a[3], a[4], a[5]);
    int hooked = layer_shared.call && layer_libc_trusted && layer_libc_placed;
    if ((nr == NR_EXECVE || nr == 281) && !owner && (uint32_t)sc(172, 0, 0, 0, 0, 0, 0) != layer_pid) {
        // A vfork child: the kernel gives the stack back when the new program starts
        owner = layer_my_owner();
        sc(96, (i64)owner, 0, 0, 0, 0, 0);
        i64 r = layer_answer(u, nr, a, owner);
        sc(96, 0, 0, 0, 0, 0, 0);
        return r;
    }
    switch (nr) {
    case 72: return layer_masked(nr, a, 5);
    case 73: return layer_masked(nr, a, 3);
    case 22: case 441: return layer_masked(nr, a, 4);
    case 133: return layer_masked(nr, a, 0);
    case 135: return layer_masked(nr, a, 1);
    case 134:
        if (a[0] == 31) break;
        return layer_sigaction(a);
    case 220: if (hooked && !a[1] && a[0] == 17) break; return layer_clone(u, a);
    case NR_MMAP: return layer_ldso_mmap(a);
    }
    // ld.so opens files while the C library's own locks are held; it needs the paths and nothing else
    int from_ldso = u->pc >= DDL_LDSO && u->pc < DDL_LDSO + DDL_LDSO_SIZE;
    if (from_ldso && nr == NR_OPENAT) return layer_ldso_open(nr, a);
    if (hooked && !from_ldso) return layer_shared.call(nr, a);
    if (nr == 134) return 0;
    return layer_builtin(nr, a);
}

__attribute__((used)) void layer_sigsys(int sig, struct layer_siginfo *si, struct layer_uctx *u) {
    // Another signal would start at the top of the program's signal stack, over the frame this returns
    // through. It gets the part below that; returning from the signal puts the program's setting back.
    uint64_t frame = (uint64_t)si & ~15ul;
    if (u->ss_size && !(u->ss_flags & 2) && frame > u->ss_sp && frame <= u->ss_sp + u->ss_size) {
        struct { uint64_t sp; int32_t flags, pad; uint64_t size; } below = { u->ss_sp, 0, 0, frame - 256 - u->ss_sp };
        if (sc(132, (i64)&below, 0, 0, 0, 0, 0) != 0) {
            below.flags = 2;
            sc(132, (i64)&below, 0, 0, 0, 0, 0);
        }
    }
    // A program without the hook inherits the clock filter of a restored session but reads the kernel's own
    // clock, so its deadlines are right as they are.
    if (si->code == 1 && si->error == DDL_CLOCK_TRAP && !layer_shared.sigsys) {
        u64 c[6];
        for (int i = 0; i < 6; i++) c[i] = u->x[i];
        c[si->nr == 98 ? 4 : 5] = DDL_CLOCK_MARK;
        u->x[0] = (u64)sc(si->nr, c[0], c[1], c[2], c[3], c[4], c[5]);
        return;
    }
    if (si->code != 1 || si->arch != AUDIT_ARCH_AARCH64 || (si->error != DDL_TRAP && (si->error || layer_shared.sigsys))) {
        if (layer_shared.sigsys) {
            layer_shared.sigsys(sig, si, u);
            return;
        }
        struct layer_action none = { 0, 0, 0, 0 };
        sc(134, 31, (i64)&none, 0, 8, 0, 0);
        sc(131, sc(172, 0, 0, 0, 0, 0, 0), sc(NR_GETTID, 0, 0, 0, 0, 0, 0), 31, 0, 0, 0);
        return;
    }
    if (si->nr == DDL_NR_PROBE) { // Android's own filter traps it as well
        if (si->error == DDL_TRAP) layer_filtered = 1;
        u->x[0] = (u64)-38;
        return;
    }
    u64 a[6];
    for (int i = 0; i < 6; i++) a[i] = u->x[i];
    // Made while another is being answered: once by a signal handler that ran meanwhile, but time and again
    // only by a library that the hook's wrappers go through and that makes its calls itself
    int depth = 0;
    int32_t *mine = layer_my_owner();
    if (mine) layer_came_from[mine - layer_owner] = u->sp;
    for (int32_t *o = layer_owner_of(u->sp); o && depth < 6; o = layer_owner_of(layer_came_from[o - layer_owner])) depth++;
    if (depth == 6) {
        u->x[0] = (u64)sc(si->nr, a[0], a[1], a[2], a[3], a[4], a[5]);
        return;
    }
    u->x[0] = (u64)layer_answer(u, si->nr, a, 0);
    // The return sets the mask from before the call. The call may have changed it, and so may a handler of the
    // program's that ran meanwhile.
    sc(135, 0, 0, (i64)&u->sigmask, 8, 0, 0);
}

// ---- The filter -------------------------------------------------------------------------------

static const uint16_t layer_traps[] = {
    5, 6, 8, 9, 11, 12, 14, 15, 17, 27, 33, 34, 35, 36, 37, 38, 43, 45, 48, 49, 51, 53, 54, 56, 78, 79, 88, // paths
    291, 437, 439, 452, 264, 276,
    55, 143, 144, 145, 146, 147, 148, 149, 150, 151, 152, 158, 159, 174, 175, 176, 177, // who it is
    95, 129, 130, 131, 173, 260, 221, 281, 424, 434, 435, 438,                          // processes
    39, 40, 41, 97, 161, 268, 277, 444, 445, 446,                                       // sandboxes
    200, 203, 211, 212, 436,
    133, 134, 139,
};
static const uint16_t layer_maybe[] = {22, 72, 73, 135, 206, 209, 220, 441, NR_MMAP};

static struct sock_filter layer_prog[256];
static int layer_np;
static void layer_op(uint16_t code, uint8_t jt, uint8_t jf, uint32_t k) {
    layer_prog[layer_np++] = (struct sock_filter){code, jt, jf, k};
}
#define LAYER_LD(off) layer_op(BPF_LD | BPF_W | BPF_ABS, 0, 0, (off))
#define LAYER_ARG(i) (16 + 8 * (i))
#define LAYER_ALLOW layer_op(BPF_RET | BPF_K, 0, 0, SECCOMP_RET_ALLOW)

// Which calls to look at is decided by the number alone, so that the kernel can remember that the others
// (futex, read, write, ioctl...) always pass and skip the filter for them.
static i64 layer_install(void) {
    layer_pid = (uint32_t)sc(172, 0, 0, 0, 0, 0, 0); // a restored process has a new one
    int to_where[ARRAY(layer_maybe) + 16], where = 0, group_maybe[16], maybes = 0;
    layer_np = 0;
    LAYER_LD(4);
    layer_op(BPF_JMP | BPF_JEQ | BPF_K, 1, 0, AUDIT_ARCH_AARCH64);
    LAYER_ALLOW;
    LAYER_LD(0);
    layer_op(BPF_JMP | BPF_JEQ | BPF_K, 0, 1, DDL_NR_PROBE);
    layer_op(BPF_RET | BPF_K, 0, 0, SECCOMP_RET_TRAP | DDL_TRAP);
    layer_op(BPF_JMP | BPF_JGE | BPF_K, 0, 1, 512);
    LAYER_ALLOW;
    layer_op(BPF_ALU | BPF_AND | BPF_K, 0, 0, 31);
    layer_op(BPF_MISC | BPF_TAX, 0, 0, 0);
    LAYER_LD(0);
    layer_op(BPF_ALU | BPF_RSH | BPF_K, 0, 0, 5);
    for (uint32_t g = 0; g < 16; g++) {
        uint32_t t = 0, c = 0;
        for (u64 i = 0; i < ARRAY(layer_traps); i++)
            if (layer_traps[i] >> 5 == g) t |= 1u << (layer_traps[i] & 31);
        for (u64 i = 0; i < ARRAY(layer_maybe); i++)
            if (layer_maybe[i] >> 5 == g) c |= 1u << (layer_maybe[i] & 31);
        if (!t && !c) continue;
        layer_op(BPF_JMP | BPF_JEQ | BPF_K, 0, 7, g);
        layer_op(BPF_LD | BPF_IMM, 0, 0, 1);
        layer_op(BPF_ALU | BPF_LSH | BPF_X, 0, 0, 0);
        layer_op(BPF_JMP | BPF_JSET | BPF_K, 0, 1, t);
        to_where[where++] = layer_np;
        layer_op(BPF_JMP | BPF_JA, 0, 0, 0);
        layer_op(BPF_JMP | BPF_JSET | BPF_K, 0, 1, c);
        group_maybe[maybes++] = layer_np;
        layer_op(BPF_JMP | BPF_JA, 0, 0, 0);
        LAYER_ALLOW;
    }
    LAYER_ALLOW;
    for (int i = 0; i < maybes; i++) layer_prog[group_maybe[i]].k = (uint32_t)(layer_np - group_maybe[i] - 1);
    LAYER_LD(0);
    for (u64 i = 0; i < ARRAY(layer_maybe); i++) {
        int nr = layer_maybe[i], at = layer_np;
        layer_op(BPF_JMP | BPF_JEQ | BPF_K, 0, 0, (uint32_t)nr);
        if (nr == NR_MMAP) { // only ld.so's, to give the C library its place
            LAYER_LD(12);
            layer_op(BPF_JMP | BPF_JEQ | BPF_K, 0, 4, (uint32_t)(DDL_LDSO >> 32));
            LAYER_LD(8);
            layer_op(BPF_JMP | BPF_JGE | BPF_K, 0, 2, (uint32_t)DDL_LDSO);
            layer_op(BPF_JMP | BPF_JGE | BPF_K, 1, 0, (uint32_t)(DDL_LDSO + DDL_LDSO_SIZE));
            layer_op(BPF_RET | BPF_K, 0, 0, SECCOMP_RET_TRAP | DDL_TRAP);
        } else {
            int pointer = -1;
            uint32_t k = 0;
            switch (nr) {
            case 22: case 441: case 206: pointer = 4; break; // the mask, the address
            case 72: pointer = 5; break;
            case 73: pointer = 3; break;
            case 135: pointer = 1; break;
            case 209: LAYER_LD(LAYER_ARG(2)); k = 17; break; // SO_PEERCRED
            case 220: LAYER_LD(LAYER_ARG(0)); layer_op(BPF_ALU | BPF_AND | BPF_K, 0, 0, 0x100); break; // CLONE_VM
            }
            // clone traps without CLONE_VM, getsockopt with its one option, the others with the pointer set
            if (pointer >= 0) {
                LAYER_LD(LAYER_ARG(pointer));
                layer_op(BPF_JMP | BPF_JEQ | BPF_K, 0, 2, 0);
                LAYER_LD(LAYER_ARG(pointer) + 4);
                layer_op(BPF_JMP | BPF_JEQ | BPF_K, 1, 0, 0);
            } else {
                layer_op(BPF_JMP | BPF_JEQ | BPF_K, 0, 1, k);
            }
            to_where[where++] = layer_np;
            layer_op(BPF_JMP | BPF_JA, 0, 0, 0);
        }
        LAYER_ALLOW;
        layer_prog[at].jf = (uint8_t)(layer_np - at - 1);
    }
    LAYER_ALLOW;
    for (int i = 0; i < where; i++) layer_prog[to_where[i]].k = (uint32_t)(layer_np - to_where[i] - 1);
    LAYER_LD(12);
    layer_op(BPF_JMP | BPF_JEQ | BPF_K, 0, 3, (uint32_t)(DDL_BASE >> 32));
    LAYER_LD(8);
    layer_op(BPF_JMP | BPF_JGE | BPF_K, 1, 0, (uint32_t)DDL_WINDOW);
    LAYER_ALLOW;
    layer_op(BPF_RET | BPF_K, 0, 0, SECCOMP_RET_TRAP | DDL_TRAP);
    struct sock_fprog prog = {.len = (unsigned short)layer_np, .filter = layer_prog};
    i64 r = sc(167, 38, 1, 0, 0, 0, 0);
    return r ? r : sc(167, 22, 2, (i64)&prog, 0, 0, 0);
}

// ---- The start of a program -------------------------------------------------------------------

__attribute__((noinline)) static i64 layer_raw(i64 nr, i64 a, i64 b, i64 c, i64 d, i64 e, i64 f) {
    return sc(nr, a, b, c, d, e, f);
}

static uint32_t layer_first(char *out, u64 cap, const char *const *names) {
    for (; *names; names++) {
        u64 n = slen(*names);
        if (layer_hdr.root_len + n + 1 > cap) continue;
        mcopy(out, layer_hdr.root, layer_hdr.root_len);
        mcopy(out + layer_hdr.root_len, *names, n + 1);
        if (sc(NR_FACCESSAT, AT_FDCWD, (i64)out, 0, 0, 0, 0) == 0) return (uint32_t)(layer_hdr.root_len + n);
    }
    out[0] = '\0';
    return 0;
}

static void layer_describe(char **envp, const char *program) {
    static const char *const ldsos[] = {"/usr/lib/ld-linux-aarch64.so.1", "/lib/ld-linux-aarch64.so.1", 0};
    static const char *const hooks[] = {"/usr/lib/libddnatv-hook.so", "/lib/libddnatv-hook.so", 0};
    static const char *const runners[] = {"/usr/bin/bash", "/bin/bash", "/usr/bin/env", 0};
    static const char *const dirs[] = {"/usr/lib", "/usr/lib/aarch64-linux-gnu", "/usr/local/lib", "/usr/lib/systemd"};
    struct gosys_hdr *h = &layer_hdr;
    const char *root = env_get(envp, "DDNATV_ROOT");
    u64 n = root ? slen(root) : 0;
    while (n > 1 && root[n - 1] == '/') n--;
    if (n > 0 && n < sizeof(h->root) && root[0] == '/') {
        mcopy(h->root, root, n);
        h->root_len = (u32)n;
        h->ldso_len = layer_first(h->ldso, sizeof(h->ldso), ldsos);
        h->hook_len = layer_first(h->hook, sizeof(h->hook), hooks);
        h->runner_len = h->ldso_len ? layer_first(h->runner, sizeof(h->runner), runners) : 0;
        if (h->runner_len && layer_ends_with(h->runner, h->runner_len, "/bash")) h->flags |= GOSYS_FLAG_RUNNER_IS_BASH;
        const char *libs = env_get(envp, "DDNATV_LIBRARY_PATH");
        u64 used = libs ? slen(libs) : 0;
        if (used && used < sizeof(h->libs)) {
            mcopy(h->libs, libs, used + 1);
        } else {
            used = 0;
            for (u64 i = 0; i < ARRAY(dirs); i++) {
                u64 d = slen(dirs[i]);
                if (used + h->root_len + d + 2 > sizeof(h->libs)) break;
                if (used) h->libs[used++] = ':';
                mcopy(h->libs + used, h->root, h->root_len);
                mcopy(h->libs + used + h->root_len, dirs[i], d + 1);
                used += h->root_len + d;
            }
        }
        h->libs_len = (u32)used;
        const char *binds = env_get(envp, "DDNATV_BINDS");
        n = binds ? slen(binds) : 0;
        if (n && n < sizeof(layer_binds)) mcopy(layer_binds, binds, n + 1);
    }
    const char *user = env_get(envp, "DDNATV_USER");
    layer_as_app = user && seq(user, "app");
    n = slen(program);
    if (n < sizeof(layer_program)) mcopy(layer_program, program, n + 1);
}

// The handler of an Android program runs where the call was made, not on the program's signal stack (layer_stays).
static void layer_for_android(void) {
    struct layer_action act = { (uint64_t)layer_entry, 0x4 | 0x40000000, 0, 0 };
    layer_android = 1;
    sc(134, 31, (i64)&act, 0, 8, 0, 0);
}

// Before anything of the program is loaded. Whether the layer is on for it: DDNATV_LAYER=1 starts it, and
// what a program with the layer on starts has the filter whatever is in its environment.
static int layer_start(char **envp) {
    struct layer_action act = { (uint64_t)layer_entry, 0x4 | 0x08000000 | 0x40000000, 0, 0 }, before;
    layer_pid = (uint32_t)sc(172, 0, 0, 0, 0, 0, 0);
    sc(134, 31, (i64)&act, (i64)&before, 8, 0, 0);
    u64 bit = SIGSYS_BIT, mask;
    sc(135, 1, (i64)&bit, (i64)&mask, 8, 0, 0);
    // From outside the window, where the filter's answer to the number does not depend on the place
    sc(DDL_NR_PROBE, 0, 0, 0, 0, 0, 0);
    const char *on = env_get(envp, "DDNATV_LAYER");
    if (!layer_filtered && on && on[0] == '1' && !on[1] && layer_install() == 0) layer_filtered = 1;
    if (!layer_filtered) {
        sc(134, 31, (i64)&before, 0, 8, 0, 0);
        sc(135, 2, (i64)&mask, 0, 8, 0, 0);
        return 0;
    }
    i64 n = sc(NR_READLINKAT, AT_FDCWD, (i64)"/proc/self/exe", (i64)layer_exe, sizeof(layer_exe) - 1, 0, 0);
    layer_exe[n > 0 ? n : 0] = '\0';
    char **past = envp;
    while (*past) past++;
    for (const u64 *aux = (const u64 *)(past + 1); aux[0]; aux += 2)
        if (aux[0] == 6 /* AT_PAGESZ */) layer_string_max = 32 * aux[1];
    layer_shared.version = DDL_VERSION;
    layer_shared.on = 1;
    layer_shared.forked = layer_forked;
    layer_shared.install = layer_install;
    layer_shared.raw = layer_raw;
    layer_shared.leave = layer_leave;
    return 1;
}
