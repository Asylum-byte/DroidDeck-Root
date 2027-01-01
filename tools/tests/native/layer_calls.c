// Makes its system calls itself, as FEX and Go programs do, and checks what the layer answers.
// Built static and dynamic; run through libddexec.so with DDNATV_LAYER=1 on a device (tools/nativeguest/layer/README.md).
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <spawn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/sendfile.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/un.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

extern char **environ;

#ifdef __x86_64__ // for FEX
#define PC uc_mcontext.gregs[REG_RIP]
#define SP uc_mcontext.gregs[REG_RSP]
#define FP uc_mcontext.gregs[REG_RBP]
#define LR uc_mcontext.gregs[REG_RIP]
static long raw(long n, long a, long b, long c, long d, long e, long f) {
    register long r10 __asm__("r10") = d;
    register long r8 __asm__("r8") = e;
    register long r9 __asm__("r9") = f;
    __asm__ volatile("syscall" : "+a"(n) : "D"(a), "S"(b), "d"(c), "r"(r10), "r"(r8), "r"(r9) : "rcx", "r11", "memory", "cc");
    return n;
}
#else
#define PC uc_mcontext.pc
#define SP uc_mcontext.sp
#define FP uc_mcontext.regs[29]
#define LR uc_mcontext.regs[30]
static long raw(long n, long a, long b, long c, long d, long e, long f) {
    register long x8 __asm__("x8") = n;
    register long x0 __asm__("x0") = a;
    register long x1 __asm__("x1") = b;
    register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d;
    register long x4 __asm__("x4") = e;
    register long x5 __asm__("x5") = f;
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5) : "memory", "cc");
    return x0;
}
#endif
#define R(n, ...) R_(n, ##__VA_ARGS__, 0, 0, 0, 0, 0, 0)
#define R_(n, a, b, c, d, e, f, ...) raw(n, (long)(a), (long)(b), (long)(c), (long)(d), (long)(e), (long)(f))

static int failures;
static void check(const char *what, int ok, long got) {
    printf("%s %s", ok ? "ok  " : "FAIL", what);
    if (!ok) printf(" (%ld)", got);
    printf("\n");
    fflush(stdout);
    failures += !ok;
}

static volatile sig_atomic_t handled;
static void on_usr1(int sig) {
    (void)sig;
    char b[256];
    // every signal is blocked here (sa_mask), and the call is trapped all the same
    long fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY);
    if (fd >= 0 && R(SYS_read, fd, b, sizeof(b)) > 0) handled++;
    if (fd >= 0) R(SYS_close, fd);
}

// The mask a program goes back to is in its signal's frame, where it may change it. The signal comes during a
// trapped call, so the handler gets to use a good part of the layer's stack.
static void on_usr2(int sig, siginfo_t *info, void *context) {
    (void)sig, (void)info;
    volatile char deep[600 * 1024];
    for (size_t i = 0; i < sizeof(deep); i += 4096) deep[i] = 1;
    memset(&((ucontext_t *)context)->uc_sigmask, 0xff, 8);
}

static void *many(void *arg) {
    long bad = 0;
    for (int i = 0; i < 3000; i++) {
        long fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY | O_CLOEXEC);
        if (fd < 0) bad++;
        else R(SYS_close, fd);
    }
    *(long *)arg = bad;
    return NULL;
}

// For a save and restore while it runs: each thread's own calls have to go on being answered.
static volatile long loop_ok, loop_bad;
static void *loop(void *arg) {
    (void)arg;
    for (;;) {
        long fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY | O_CLOEXEC);
        __atomic_add_fetch(fd >= 0 ? &loop_ok : &loop_bad, 1, __ATOMIC_RELAXED);
        if (fd >= 0) R(SYS_close, fd);
        usleep(2000);
    }
}

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (double)t.tv_sec * 1e9 + (double)t.tv_nsec;
}

static double cost(int rawcall) {
    double best = 1e18;
    for (int round = 0; round < 5; round++) {
        double start = now();
        for (int i = 0; i < 4000; i++) {
            if (rawcall) R(SYS_faccessat, AT_FDCWD, "/etc/os-release", F_OK);
            else faccessat(AT_FDCWD, "/etc/os-release", F_OK, 0);
        }
        double each = (now() - start) / 4000;
        if (each < best) best = each;
    }
    return best;
}

// Where a crash was, as "library+offset": there is no debugger on the device
static void on_segv(int sig, siginfo_t *info, void *context) {
    ucontext_t *u = context;
    unsigned long at[34] = {(unsigned long)u->PC, (unsigned long)u->LR};
    int n = 2;
    unsigned long *fp = (unsigned long *)u->FP;
    for (; n < 14 && fp && !((unsigned long)fp & 7); n++) {
        at[n] = fp[1];
        if (fp[0] <= (unsigned long)fp) break;
        fp = (unsigned long *)fp[0];
    }
    printf("signal %d at address %p, sp %llx\n", sig, info->si_addr, (unsigned long long)u->SP);
    FILE *maps = fopen("/proc/self/maps", "r");
    char line[600];
    while (maps && fgets(line, sizeof(line), maps)) {
        unsigned long lo, hi, off;
        if (sscanf(line, "%lx-%lx %*s %lx", &lo, &hi, &off) != 3) continue;
        for (int i = 0; i < n; i++)
            if (at[i] >= lo && at[i] < hi) printf("  #%d %lx %s+%lx\n", i, at[i], strrchr(line, ' ') + 1 + 0 * (line[strcspn(line, "\n")] = 0), at[i] - lo + off);
    }
    fflush(stdout);
    _exit(139);
}

int main(int argc, char **argv) {
    static char crash_stack[65536];
    stack_t crash = {.ss_sp = crash_stack, .ss_size = sizeof(crash_stack)};
    sigaltstack(&crash, NULL);
    struct sigaction segv = {.sa_sigaction = on_segv, .sa_flags = SA_SIGINFO | SA_ONSTACK};
    sigaction(SIGSEGV, &segv, NULL);
    char b[4096];
    struct stat st;
    long r, fd;

    if (argc > 1 && strcmp(argv[1], "exit7") == 0) return 7;
    if (argc > 2 && strcmp(argv[1], "loop") == 0) {
        int log = open(argv[2], O_WRONLY | O_CREAT | O_TRUNC | O_APPEND, 0644);
        pthread_t t;
        for (int i = 0; i < 3; i++) pthread_create(&t, NULL, loop, NULL);
        for (int i = 0; i < 200; i++) {
            dprintf(log, "%d: %ld answered, %ld not\n", i, loop_ok, loop_bad);
            usleep(100000);
        }
        return 0;
    }
    if (argc > 1 && strcmp(argv[1], "six") == 0) return R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY) >= 0 ? 6 : 7;
    if (argc > 1 && strcmp(argv[1], "cost") == 0) {
        double through_libc = cost(0), own = cost(1);
        double start = now();
        for (int i = 0; i < 200000; i++) R(SYS_getpid);
        printf("faccessat: C library %.0f ns, own call %.0f ns; getpid %.0f ns\n", through_libc, own, (now() - start) / 200000);
        return 0;
    }

    fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY);
    r = fd >= 0 ? R(SYS_read, fd, b, sizeof(b) - 1) : fd;
    b[r > 0 ? r : 0] = 0;
    check("opens the rootfs's /etc/os-release", strstr(b, "NAME=") != NULL, r);
    if (fd >= 0) R(SYS_close, fd);

    r = R(SYS_newfstatat, AT_FDCWD, "/usr/bin", &st, 0);
    check("stats /usr/bin", r == 0 && S_ISDIR(st.st_mode), r);
    struct statx sx = {0};
    r = R(SYS_statx, AT_FDCWD, "/tmp", 0, STATX_BASIC_STATS, &sx);
    long r1 = R(SYS_newfstatat, AT_FDCWD, "/tmp", &st, 0);
    check("a directory of its own is its own", r == 0 && r1 == 0 && sx.stx_uid == R(SYS_getuid) && st.st_uid == sx.stx_uid && st.st_gid == sx.stx_gid
          && st.st_gid == R(SYS_getgid), (long)st.st_uid);
    r = R(SYS_faccessat, AT_FDCWD, "/no/such/file", F_OK);
    check("a file that is not there is ENOENT", r == -ENOENT, r);
    r = R(SYS_openat, AT_FDCWD, 8, O_RDONLY);
    check("a bad pointer is EFAULT", r == -EFAULT, r);

    r = R(SYS_chdir, "/usr/lib");
    memset(b, 0, sizeof(b));
    r = R(SYS_getcwd, b, sizeof(b));
    char cwd[4096];
    check("getcwd is what the C library's is", r > 0 && getcwd(cwd, sizeof(cwd)) && strcmp(b, cwd) == 0 && r == (long)strlen(b) + 1, r);

    char shown[256];
    R(SYS_unlinkat, AT_FDCWD, "/tmp/layer-link", 0);
    R(SYS_symlinkat, "/etc/os-release", AT_FDCWD, "/tmp/layer-link");
    long n = R(SYS_readlinkat, AT_FDCWD, "/tmp/layer-link", shown, sizeof(shown));
    r = R(SYS_newfstatat, AT_FDCWD, "/tmp/layer-link", &st, AT_SYMLINK_NOFOLLOW);
    check("a link is as long as its target", r == 0 && n == 15 && st.st_size == n, st.st_size);
    memset(&sx, 0, sizeof(sx));
    r = R(SYS_statx, AT_FDCWD, "/tmp/layer-link", AT_SYMLINK_NOFOLLOW, STATX_BASIC_STATS, &sx);
    check("for statx too", r == 0 && (long)sx.stx_size == n, r);
    R(SYS_unlinkat, AT_FDCWD, "/tmp/layer-link", 0);
    r = R(SYS_newfstatat, AT_FDCWD, "/tmp", &st, 0);
    check("files belong to the program's user", r == 0 && (long)st.st_uid == R(SYS_getuid), st.st_uid);

    r = R(SYS_getcwd, 0, 4096);
    check("getcwd without a buffer is EFAULT", r == -EFAULT, r);
    r = R(SYS_newfstatat, AT_FDCWD, "/etc/os-release", &st, AT_EMPTY_PATH);
    check("a path with AT_EMPTY_PATH is still a path", r == 0 && S_ISREG(st.st_mode), r);
    r = R(SYS_rt_sigaction, SIGUSR1, 8, 0, 8);
    errno = 0;
    check("a bad action is EFAULT", r == -EFAULT && syscall(SYS_rt_sigaction, SIGUSR1, (void *)8, NULL, 8) == -1 && errno == EFAULT, r);
    struct { const void *mask; size_t size; } nested = {(void *)8, 8};
    struct timespec no_wait = {0, 0};
    r = R(SYS_pselect6, 0, 0, 0, 0, &no_wait, &nested);
    check("a bad mask behind a good pointer is EFAULT", r == -EFAULT, r);
    size_t size = (size_t)sysconf(_SC_PAGESIZE);
    char *page = mmap(NULL, 2 * size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0), *end = page + size;
    check("a page with nothing after it", page != MAP_FAILED && mprotect(end, size, PROT_NONE) == 0, errno);
    memset(page, 'x', size);
    r = R(SYS_openat, AT_FDCWD, end - 6, O_RDONLY);
    check("a path that runs off its page is EFAULT", r == -EFAULT, r);
    r = R(SYS_execve, end - 4096, NULL, NULL);
    check("a path without an end is ENAMETOOLONG", r == -ENAMETOOLONG, r);
    char *cut[] = { memcpy(end - 7, "DDNATV_", 7), NULL };
    r = R(SYS_execve, "/system/bin/sh", NULL, cut);
    check("a variable without an end is EFAULT", r == -EFAULT, r);
    char *no_env[] = { NULL };
    r = R(SYS_execve, "/system/bin/sh", 8, no_env);
    check("a bad argument list is EFAULT", r == -EFAULT, r);
    munmap(page, 2 * size);

    char *longest = malloc(32 * size);
    memset(longest, 'x', 32 * size - 1);
    longest[32 * size - 1] = 0;
    char *long_args[] = {"sh", "-c", "exit 9", longest, NULL};
    int ended = 0;
    pid_t started = fork();
    if (started == 0) {
        R(SYS_execve, "/system/bin/sh", long_args, no_env);
        _exit(1);
    }
    waitpid(started, &ended, 0);
    check("the longest argument the kernel takes", WIFEXITED(ended) && WEXITSTATUS(ended) == 9, ended);
    free(longest);

    static const char script[] = "#!/system/bin/sh\nexit 7\n";
    char *script_args[] = {"/tmp/layer-script", NULL};
    fd = open(script_args[0], O_WRONLY | O_CREAT | O_TRUNC, 0755);
    r = write(fd, script, sizeof(script) - 1);
    close(fd);
    ended = 0;
    r = posix_spawn(&started, script_args[0], NULL, NULL, script_args, environ);
    if (r == 0) waitpid(started, &ended, 0);
    check("a script of Android's shell is spawned", r == 0 && WIFEXITED(ended) && WEXITSTATUS(ended) == 7, r ? r : ended);
    unlink(script_args[0]);

    r = R(SYS_mkdirat, AT_FDCWD, "/tmp/layer", 0755);
    fd = R(SYS_openat, AT_FDCWD, "/tmp/layer/a", O_RDWR | O_CREAT, 0644);
    check("creates a file", fd >= 0, fd);
    R(SYS_close, fd);
    r = R(SYS_renameat2, AT_FDCWD, "/tmp/layer/a", AT_FDCWD, "/tmp/layer/b", 0);
    check("renames it", r == 0, r);
    r = R(SYS_unlinkat, AT_FDCWD, "/tmp/layer/b", 0);
    check("removes it", r == 0, r);

    R(SYS_unlinkat, AT_FDCWD, "/tmp/layer.link", 0);
    r = R(SYS_symlinkat, "/etc/os-release", AT_FDCWD, "/tmp/layer.link");
    long r2 = R(SYS_readlinkat, AT_FDCWD, "/tmp/layer.link", b, sizeof(b));
    check("makes a link and reads it as it made it", r == 0 && r2 == 15 && memcmp(b, "/etc/os-release", 15) == 0, r ? r : r2);
    r = R(SYS_readlinkat, AT_FDCWD, "/tmp/layer.link", b, 8);
    check("reads the start of a link", r == 8 && memcmp(b, "/etc/os-", 8) == 0, r);
    int dir = (int)R(SYS_openat, AT_FDCWD, "/tmp", O_RDONLY | O_DIRECTORY);
    fd = R(SYS_openat, dir, "layer.link", O_RDONLY);
    r = fd >= 0 ? R(SYS_read, fd, b, sizeof(b) - 1) : fd;
    check("the kernel follows the link into the rootfs", r > 0 && memmem(b, (size_t)r, "NAME=", 5) != NULL, r);
    if (fd >= 0) R(SYS_close, fd);
    R(SYS_close, dir);
    R(SYS_unlinkat, AT_FDCWD, "/tmp/layer.link", 0);
    R(SYS_unlinkat, AT_FDCWD, "/tmp/layer", AT_REMOVEDIR);

    // In a session that was restored a second filter answers for the clocks
    struct timespec t0, until, t1;
    int word = 0;
    r = R(SYS_clock_gettime, CLOCK_MONOTONIC, &t0);
    until = t0;
    until.tv_nsec += 30000000;
    if (until.tv_nsec >= 1000000000) until.tv_nsec -= 1000000000, until.tv_sec++;
    long slept = R(SYS_futex, &word, 9 | 128, 0, &until, NULL, -1);
    long slept2 = R(SYS_clock_nanosleep, CLOCK_MONOTONIC, TIMER_ABSTIME, &until, NULL);
    R(SYS_clock_gettime, CLOCK_MONOTONIC, &t1);
    long ms = (t1.tv_sec - t0.tv_sec) * 1000 + (t1.tv_nsec - t0.tv_nsec) / 1000000;
    check("waits until a time on the clock it reads", r == 0 && slept == -ETIMEDOUT && slept2 == 0 && ms >= 29 && ms < 300, ms);

    r = R(SYS_getuid);
    check("is root", r == 0, r);

    memset(b, 0, sizeof(b));
    r = R(SYS_readlinkat, AT_FDCWD, "/proc/self/exe", b, sizeof(b) - 1);
    check("/proc/self/exe is this program", r > 0 && strstr(b, "layer_calls") != NULL && strstr(b, "/data/") != b, r);

    int s = (int)R(SYS_socket, AF_UNIX, SOCK_STREAM, 0), c = (int)R(SYS_socket, AF_UNIX, SOCK_STREAM, 0);
    struct sockaddr_un un = {.sun_family = AF_UNIX};
    strcpy(un.sun_path, "/tmp/layer.sock");
    R(SYS_unlinkat, AT_FDCWD, un.sun_path, 0);
    r = R(SYS_bind, s, &un, sizeof(un));
    check("binds a Unix socket", r == 0, r);
    R(SYS_listen, s, 4);
    r = R(SYS_connect, c, &un, sizeof(un));
    check("connects to it", r == 0, r);
    R(SYS_unlinkat, AT_FDCWD, un.sun_path, 0);
    close(s), close(c);

    uint64_t all = ~0ull, old = 0, seen = 0;
    r = R(SYS_rt_sigprocmask, SIG_BLOCK, &all, &old, 8);
    fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY);
    check("a call with every signal blocked", r == 0 && fd >= 0, fd);
    if (fd >= 0) R(SYS_close, fd);
    R(SYS_rt_sigprocmask, SIG_BLOCK, NULL, &seen, 8);
    check("and they are blocked", (seen >> (SIGUSR1 - 1) & 1) && (seen >> (SIGTERM - 1) & 1), (long)seen);
    R(SYS_rt_sigprocmask, SIG_SETMASK, &old, NULL, 8);

    struct { void *handler; unsigned long flags; void *restorer; uint64_t mask; } act = {(void *)on_usr1, 0, 0, ~0ull};
    r = R(SYS_rt_sigaction, SIGUSR1, &act, NULL, 8);
    raise(SIGUSR1);
    check("a call in a handler that blocks every signal", r == 0 && handled == 1, handled);
    {
        sigset_t one, all;
        sigemptyset(&one), sigaddset(&one, SIGUSR1);
        sigprocmask(SIG_BLOCK, &one, NULL);
        sigfillset(&all), sigdelset(&all, SIGUSR1);
        int before = handled;
        raise(SIGUSR1);
        r = ppoll(NULL, 0, &(struct timespec){1, 0}, &all);
        check("a call in a handler during ppoll", r == -1 && handled == before + 1, handled);
        raise(SIGUSR1);
        r = sigsuspend(&all);
        check("and during sigsuspend", r == -1 && handled == before + 2, handled);
        sigprocmask(SIG_UNBLOCK, &one, NULL);
        // a mask at an address whose lower half is zero
        uint64_t *far = mmap((void *)0x100000000ul, 4096, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
        if (far == (void *)0x100000000ul) {
            uint64_t kept;
            *far = ~0ul;
            R(SYS_rt_sigprocmask, SIG_SETMASK, far, &kept, 8);
            fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY);
            R(SYS_rt_sigprocmask, SIG_SETMASK, &kept, 0, 8);
            check("a call after a mask at 4 GB", fd >= 0, fd);
            if (fd >= 0) R(SYS_close, fd);
            munmap(far, 4096);
        }
    }

    struct sigaction masks = {.sa_sigaction = on_usr2, .sa_flags = SA_SIGINFO};
    sigaction(SIGUSR2, &masks, NULL);
    r = R(SYS_gettid);
    R(SYS_tgkill, getpid(), r, SIGUSR2);
    fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY);
    check("a call after a handler that has every signal blocked on its return", fd >= 0, fd);
    if (fd >= 0) R(SYS_close, fd);
    R(SYS_rt_sigprocmask, SIG_BLOCK, NULL, &seen, 8);
    check("and they are blocked", (seen >> (SIGUSR1 - 1) & 1) && (seen >> (SIGTERM - 1) & 1), (long)seen);
    R(SYS_rt_sigprocmask, SIG_SETMASK, &old, NULL, 8);

    static char alt[65536];
    stack_t ss = {.ss_sp = alt, .ss_size = sizeof(alt)}, back;
    sigaltstack(&ss, NULL);
    fd = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY);
    if (fd >= 0) R(SYS_close, fd);
    sigaltstack(NULL, &back);
    check("the signal stack is the program's again", fd >= 0 && back.ss_sp == alt && back.ss_size == sizeof(alt), (long)back.ss_size);

    int status = 0;
    long child = R(SYS_clone, SIGCHLD, 0, 0, 0, 0);
    if (child == 0) {
        long f = R(SYS_openat, AT_FDCWD, "/etc/os-release", O_RDONLY);
        raw(SYS_exit_group, f >= 0 ? 5 : 6, 0, 0, 0, 0, 0);
    }
    r = R(SYS_wait4, child, &status, 0, 0);
    check("forks and waits", r == child && WIFEXITED(status) && WEXITSTATUS(status) == 5, status);

    child = R(SYS_clone, SIGCHLD, 0, 0, 0, 0);
    if (child == 0) {
        char *v[] = {"sh", "-c", "test -f /etc/os-release && test \"$1\" = 'a b' && exit 3", "x", "a b", NULL};
        R(SYS_execve, "/bin/sh", v, environ);
        raw(SYS_exit_group, 9, 0, 0, 0, 0, 0);
    }
    r = R(SYS_wait4, child, &status, 0, 0);
    check("starts a program of the rootfs", r == child && WIFEXITED(status) && WEXITSTATUS(status) == 3, status);

    child = R(SYS_clone, SIGCHLD, 0, 0, 0, 0);
    if (child == 0) {
        char *v[] = {"/system/bin/sh", "-c", "exit 4", NULL};
        R(SYS_execve, "/system/bin/sh", v, environ);
        raw(SYS_exit_group, 9, 0, 0, 0, 0, 0);
    }
    r = R(SYS_wait4, child, &status, 0, 0);
    check("starts a program of Android's", r == child && WIFEXITED(status) && WEXITSTATUS(status) == 4, status);
    static const char *const by[] = {"a directory", "a descriptor", "a descriptor, through the C library", "a file without a name"};
    for (int how = 0; how < 4; how++) {
        child = fork();
        if (child == 0) {
            char *const args[] = {"sh", "-c", "exit 6", NULL}, *const env[] = {"PATH=/usr/bin", NULL};
            char *const self[] = {"layer_calls", "six", NULL};
            int at = (int)R(SYS_openat, AT_FDCWD, how == 0 ? "/usr/bin" : how == 3 ? "/proc/self/exe" : "/usr/bin/bash", O_RDONLY | O_CLOEXEC);
            if (how == 0) R(SYS_execveat, at, "bash", args, env, 0);
            if (how == 1) R(SYS_execveat, at, "", args, env, AT_EMPTY_PATH);
            if (how == 2) fexecve(at, args, environ);
            if (how == 3) {
                int copy = memfd_create("layer", MFD_CLOEXEC), from = open("/usr/bin/layer_calls_static", O_RDONLY);
                while (sendfile(copy, from, NULL, 1 << 20) > 0) {}
                R(SYS_execveat, copy, "", self, env, AT_EMPTY_PATH);
            }
            _exit(99);
        }
        r = waitpid(child, &status, 0);
        check(by[how], r == child && WIFEXITED(status) && WEXITSTATUS(status) == 6, status);
    }

    child = fork();
    if (child == 0) {
        char *const args[] = {"sh", "-c", "[ -d /mnt/shared ]", NULL}, *const env[] = {"PATH=/usr/bin", NULL};
        R(SYS_execve, "/usr/bin/sh", args, env);
        _exit(99);
    }
    r = waitpid(child, &status, 0);
    check("binds stay with an environment of its own", r == child && WIFEXITED(status) && WEXITSTATUS(status) == 0, status);

    char *six[] = {"sh", "-c", "exit 6", NULL};
    R(SYS_unlinkat, AT_FDCWD, "/tmp/layer-link", 0);
    R(SYS_symlinkat, "/usr/bin/sh", AT_FDCWD, "/tmp/layer-link");
    fd = (int)R(SYS_openat, AT_FDCWD, "/tmp/layer-link", O_PATH | O_NOFOLLOW);
    r = R(SYS_execveat, fd, "", six, environ, AT_EMPTY_PATH | AT_SYMLINK_NOFOLLOW);
    check("a descriptor of a link is ELOOP", r == -ELOOP, r);
    close(fd);
    R(SYS_unlinkat, AT_FDCWD, "/tmp/layer-link", 0);
    int empty = memfd_create("empty", MFD_CLOEXEC), next = dup(empty);
    close(next);
    r = R(SYS_execveat, empty, "", six, environ, AT_EMPTY_PATH);
    fd = dup(empty);
    check("a program that cannot start leaves no descriptor", r == -ENOEXEC && fd == next, r);
    close(fd);
    close(empty);

    char *none[] = {"nope", NULL};
    r = R(SYS_execve, "/usr/bin/nope", none, none + 1);
    check("a program that is not there is ENOENT", r == -ENOENT, r);

    // vfork children never return from the call that starts their program
    int bad = 0;
    for (int i = 0; i < 300; i++) {
        pid_t p = vfork();
        if (p == 0) {
            char *v[] = {argv[0], "exit7", NULL};
            extern char **environ;
            R(SYS_execve, "/proc/self/exe", v, environ);
            _exit(9);
        }
        if (R(SYS_wait4, p, &status, 0, 0) != p || !WIFEXITED(status) || WEXITSTATUS(status) != 7) bad++;
    }
    check("300 programs from vfork children", bad == 0, bad);

    pthread_t t[12];
    long worse[12], sum = 0;
    for (int i = 0; i < 12; i++) pthread_create(&t[i], NULL, many, &worse[i]);
    for (int i = 0; i < 12; i++) pthread_join(t[i], NULL), sum += worse[i];
    check("12 threads at once", sum == 0, sum);

    printf("%d failed\n", failures);
    return failures != 0;
}
