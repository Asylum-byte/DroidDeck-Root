// Threads that make system calls while signals land on them. usage: signal-during-syscall SECONDS full|empty alt|noalt
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define N 4
static atomic_long calls, hits, wrong;
static atomic_int stop;
static pthread_t threads[N];
static int alt;

static void on(int s) {
    int kept = errno;
    struct stat st;
    volatile char room[2000];
    memset((char *)room, 1, sizeof room);
    if (stat("/etc/passwd", &st) != 0) wrong++;
    if (s == SIGUSR1) hits++;
    errno = kept;
}
static void *work(void *a) {
    char b[256];
    struct stat st;
    (void)a;
    if (alt) {
        stack_t ss = {.ss_sp = malloc(65536), .ss_size = 65536};
        sigaltstack(&ss, 0);
    }
    while (!stop) {
        int fd = open("/etc/passwd", O_RDONLY);
        if (fd < 0) wrong++;
        else close(fd);
        if (stat("/usr/lib", &st) != 0) wrong++;
        if (stat("/no/such/file", &st) == 0 || errno != ENOENT) wrong++;
        if (readlink("/proc/self/exe", b, sizeof b) <= 0) wrong++;
        if (!getcwd(b, sizeof b)) wrong++;
        if (access("/etc", R_OK) != 0) wrong++;
        calls += 6;
    }
    return 0;
}

int main(int argc, char **argv) {
    int secs = argc > 1 ? atoi(argv[1]) : 5;
    struct sigaction sa = {.sa_handler = on, .sa_flags = SA_RESTART};
    if (chdir("/usr/lib") != 0) {
        perror("/usr/lib");
        return 2;
    }
    if (argc < 3 || !strcmp(argv[2], "full")) sigfillset(&sa.sa_mask);
    alt = argc > 3 && !strcmp(argv[3], "alt");
    if (alt) sa.sa_flags |= SA_ONSTACK;
    sigaction(SIGUSR1, &sa, 0);
    sigaction(SIGCHLD, &sa, 0);
    sigset_t used;
    sigemptyset(&used);
    sigaddset(&used, SIGUSR1);
    sigaddset(&used, SIGCHLD);
    pthread_sigmask(SIG_UNBLOCK, &used, 0);
    for (long i = 0; i < N; i++) pthread_create(&threads[i], 0, work, (void *)i);
    time_t end = time(0) + secs;
    for (long i = 0; time(0) < end; i++) {
        pthread_kill(threads[i % N], SIGUSR1);
        if (i % 500 == 0) {
            pid_t p = fork();
            if (p == 0) _exit(0);
            int st;
            while (waitpid(p, &st, 0) < 0 && errno == EINTR) {}
            if (st) printf("child %x\n", st);
        }
        usleep(150);
    }
    stop = 1;
    for (int i = 0; i < N; i++) pthread_join(threads[i], 0);
    printf("calls %ld hits %ld wrong %ld\n", (long)calls, (long)hits, (long)wrong);
    return wrong != 0 || hits == 0;
}
