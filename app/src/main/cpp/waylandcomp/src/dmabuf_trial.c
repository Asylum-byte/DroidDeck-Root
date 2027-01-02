#define _GNU_SOURCE
#include "dmabuf_trial.h"
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

extern char **environ;

static int64_t trial_now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static int trial_spawn(const char *binary, int fd, uint64_t size, int written, int alive, pid_t *pid) {
    char bytes[24];
    snprintf(bytes, sizeof(bytes), "%" PRIu64, size);
    char *const argv[] = {(char *)binary, bytes, written ? "write" : "read", NULL};
    const pid_t child = fork();
    if (child < 0) return -1;
    if (child == 0) {
        sigset_t none;
        sigemptyset(&none);
        sigprocmask(SIG_SETMASK, &none, NULL);
        if (dup2(fd, DD_DMABUF_TRIAL_FD) == DD_DMABUF_TRIAL_FD && dup2(alive, DD_DMABUF_TRIAL_ALIVE_FD) == DD_DMABUF_TRIAL_ALIVE_FD)
            execve(binary, argv, environ);
        _exit(127);
    }
    *pid = child;
    return 0;
}

static pid_t trial_reap(pid_t pid, int *status, int flags) {
    pid_t got;
    do { got = waitpid(pid, status, flags); } while (got < 0 && errno == EINTR);
    return got;
}

static int trial_pipe(int alive[2]) {
    int raw[2];
    if (pipe2(raw, O_CLOEXEC) != 0) return -1;
    for (int i = 0; i < 2; i++) {
        alive[i] = fcntl(raw[i], F_DUPFD_CLOEXEC, DD_DMABUF_TRIAL_ALIVE_FD + 1);
        close(raw[i]);
    }
    if (alive[0] >= 0 && alive[1] >= 0) return 0;
    if (alive[0] >= 0) close(alive[0]);
    if (alive[1] >= 0) close(alive[1]);
    return -1;
}

static int trial_wait(int alive, int limit_ms) {
    const int64_t deadline = trial_now_ms() + limit_ms;
    struct pollfd p = {.fd = alive};
    int r;
    do {
        const int64_t left = deadline - trial_now_ms();
        r = poll(&p, 1, left > 0 ? (int)left : 0);
    } while (r < 0 && errno == EINTR);
    return r > 0;
}

enum dd_dmabuf_trial_result dd_dmabuf_trial_run(const char *binary, int fd, uint64_t size, int written, int limit_ms) {
    if (!binary || fd < 0 || !size) return DD_DMABUF_TRIAL_NOT_RUN;
    int alive[2];
    if (trial_pipe(alive) != 0) return DD_DMABUF_TRIAL_NOT_RUN;
    const int source = fcntl(fd, F_DUPFD_CLOEXEC, DD_DMABUF_TRIAL_FD + 1);
    pid_t pid = -1;
    const int spawned = source < 0 ? -1 : trial_spawn(binary, source, size, written, alive[1], &pid);
    if (source >= 0) close(source);
    close(alive[1]);
    const int ended = spawned == 0 && trial_wait(alive[0], limit_ms);
    close(alive[0]);
    if (spawned != 0) return DD_DMABUF_TRIAL_NOT_RUN;
    int status = 0;
    pid_t got = ended ? 0 : trial_reap(pid, &status, WNOHANG);
    if (got == 0) {
        kill(pid, SIGKILL);
        got = trial_reap(pid, &status, 0);
        if (!ended) return DD_DMABUF_TRIAL_TIMED_OUT;
    }
    if (got != pid) return DD_DMABUF_TRIAL_NOT_RUN;
    if (WIFSIGNALED(status)) return DD_DMABUF_TRIAL_CRASHED;
    if (!WIFEXITED(status)) return DD_DMABUF_TRIAL_NOT_RUN;
    switch (WEXITSTATUS(status)) {
    case 0: return DD_DMABUF_TRIAL_IMPORTED;
    case 1: return DD_DMABUF_TRIAL_REFUSED;
    default: return DD_DMABUF_TRIAL_NOT_RUN;
    }
}

const char *dd_dmabuf_trial_name(enum dd_dmabuf_trial_result result) {
    switch (result) {
    case DD_DMABUF_TRIAL_IMPORTED: return "imported";
    case DD_DMABUF_TRIAL_REFUSED: return "refused";
    case DD_DMABUF_TRIAL_CRASHED: return "crashed";
    case DD_DMABUF_TRIAL_TIMED_OUT: return "timed out";
    default: return "could not run";
    }
}
