// libddworker.so <socket>: a warm worker's process while it waits for a program to run.
//
// Ending the threads and memory of an Android app process takes the kernel most of a launch, so the
// worker becomes this small program ahead of need. The app sends one launch over the socket (struct
// launch, the fds with its bytes), hears that it is all here, and answers with the word to run it.
// Without that word, or once the app is gone, this process ends and nothing runs.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/syscall.h>
#include <unistd.h>

#define MAX_BYTES (16u << 20)
#define MAX_FDS 32768
#define FDS_PER_MESSAGE 253
// The binder fds the worker keeps open (GuestWorker.BINDER_FDS) are at this number and above
#define KEPT_FDS 900
#define MOVED_FDS 1200

// Then: a number for each fd, the affinity mask, and the folder, the arguments and the variables,
// each string with its NUL.
struct launch {
    uint32_t bytes, fds, affinity, args, vars;
    int32_t nice;
};

static int *fds;
static uint32_t fds_held;

static int take(int from, void *to, size_t size) {
    for (size_t got = 0; got < size;) {
        union {
            struct cmsghdr header;
            char bytes[CMSG_SPACE(FDS_PER_MESSAGE * sizeof(int))];
        } control;
        struct iovec part = {(char *)to + got, size - got};
        struct msghdr message = {.msg_iov = &part, .msg_iovlen = 1, .msg_control = &control, .msg_controllen = sizeof(control)};
        ssize_t n = recvmsg(from, &message, MSG_CMSG_CLOEXEC);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0 || (message.msg_flags & MSG_CTRUNC)) return 0;
        for (struct cmsghdr *c = CMSG_FIRSTHDR(&message); c; c = CMSG_NXTHDR(&message, c)) {
            if (c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_RIGHTS) continue;
            size_t count = (c->cmsg_len - CMSG_LEN(0)) / sizeof(int);
            if (fds_held + count > MAX_FDS) return 0;
            memcpy(fds + fds_held, CMSG_DATA(c), count * sizeof(int));
            fds_held += (uint32_t)count;
        }
        got += (size_t)n;
    }
    return 1;
}

static char **strings(char **at, char *end, uint32_t count) {
    char **list = calloc((size_t)count + 1, sizeof(char *));
    for (uint32_t i = 0; list && i < count; i++) {
        char *nul = *at < end ? memchr(*at, 0, (size_t)(end - *at)) : NULL;
        if (!nul) return NULL;
        list[i] = *at;
        *at = nul + 1;
    }
    return list;
}

int main(int argc, char **argv) {
    int app = argc == 2 ? atoi(argv[1]) : -1;
    struct launch launch;
    fds = malloc(MAX_FDS * sizeof(int));
    if (app < 0 || !fds || fcntl(app, F_SETFD, FD_CLOEXEC) != 0) return 127;
    if (!take(app, &launch, sizeof(launch)) || launch.bytes > MAX_BYTES || launch.fds > MAX_FDS) return 127;
    char *data = malloc((size_t)launch.bytes + 1);
    if (!data || !take(app, data, launch.bytes)) return 127;
    size_t numbers = launch.fds * sizeof(int32_t);
    if (fds_held != launch.fds || launch.affinity > launch.bytes || numbers + launch.affinity > launch.bytes) return 127;
    const int32_t *targets = (const int32_t *)data;
    char *at = data + numbers + launch.affinity, *end = data + launch.bytes;
    char **folder = strings(&at, end, 1), **args = strings(&at, end, launch.args), **vars = strings(&at, end, launch.vars);
    if (!folder || !args || !vars || !args[0]) return 127;

    // Out of the way first, so that placing one fd cannot overwrite another not yet placed
    int above = MOVED_FDS;
    for (uint32_t i = 0; i < launch.fds; i++) {
        if (targets[i] < 0) return 127;
        if (targets[i] >= above) above = targets[i] + 1;
    }
    for (uint32_t i = 0; i < launch.fds; i++) {
        int moved = fcntl(fds[i], F_DUPFD_CLOEXEC, above);
        if (moved < 0) return 127;
        close(fds[i]);
        fds[i] = moved;
    }
    int moved = fcntl(app, F_DUPFD_CLOEXEC, above);
    if (moved < 0) return 127;
    close(app);
    app = moved;
    char word = 1;
    if (send(app, &word, 1, MSG_NOSIGNAL) != 1 || !take(app, &word, 1) || word != 1) return 127;

    for (uint32_t i = 0; i < launch.fds; i++) {
        // Closing the last binder fd would tell Android that this process died
        if (targets[i] >= KEPT_FDS && fcntl(targets[i], F_GETFD) == 0) fcntl(targets[i], F_DUPFD, above);
        if (dup3(fds[i], targets[i], 0) < 0) return 127;
    }
    // A session of its own: in zygote's process group, a program signalling its group (kill(0, sig))
    // would reach every process of the app.
    setsid();
    if (folder[0][0]) (void)!chdir(folder[0]);
    // Android runs this process at the top app's priority; the program gets its asker's, as a forked child would
    setpriority(PRIO_PROCESS, 0, launch.nice);
    if (launch.affinity) syscall(SYS_sched_setaffinity, 0, (size_t)launch.affinity, data + numbers);
    // Android's runtime blocked some; the program's hook blocks what the request says (DDH_SIGMASK)
    sigset_t none;
    sigemptyset(&none);
    sigprocmask(SIG_SETMASK, &none, NULL);
    execve(args[0], args, vars);
    return 127;
}
