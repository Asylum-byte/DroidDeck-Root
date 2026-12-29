#define _GNU_SOURCE
#include "dmabuf_trial.h"
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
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

static int trial_spawn(const char *binary, int fd, uint64_t size, int written, pid_t *pid) {
    char bytes[24];
    snprintf(bytes, sizeof(bytes), "%" PRIu64, size);
    char *const argv[] = {(char *)binary, bytes, written ? "write" : "read", NULL};
    const pid_t child = fork();
    if (child < 0) return -1;
    if (child == 0) {
        sigset_t none;
        sigemptyset(&none);
        sigprocmask(SIG_SETMASK, &none, NULL);
        if (dup2(fd, DD_DMABUF_TRIAL_FD) == DD_DMABUF_TRIAL_FD) execve(binary, argv, environ);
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

enum dd_dmabuf_trial_result dd_dmabuf_trial_run(const char *binary, int fd, uint64_t size, int written, int limit_ms) {
    if (!binary || fd < 0 || !size) return DD_DMABUF_TRIAL_NOT_RUN;
    const int source = fcntl(fd, F_DUPFD_CLOEXEC, DD_DMABUF_TRIAL_FD + 1);
    if (source < 0) return DD_DMABUF_TRIAL_NOT_RUN;
    pid_t pid = -1;
    const int spawned = trial_spawn(binary, source, size, written, &pid);
    close(source);
    if (spawned != 0) return DD_DMABUF_TRIAL_NOT_RUN;
    const int64_t deadline = trial_now_ms() + limit_ms;
    int status = 0;
    for (;;) {
        const pid_t got = trial_reap(pid, &status, WNOHANG);
        if (got == pid) break;
        if (got < 0) return DD_DMABUF_TRIAL_NOT_RUN;
        if (trial_now_ms() >= deadline) {
            kill(pid, SIGKILL);
            trial_reap(pid, &status, 0);
            return DD_DMABUF_TRIAL_TIMED_OUT;
        }
        const struct timespec pause = {.tv_nsec = 2000000};
        nanosleep(&pause, NULL);
    }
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
