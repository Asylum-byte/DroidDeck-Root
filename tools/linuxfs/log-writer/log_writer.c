#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define CARD_LIST "/run/droiddeck/card"
#define CARD_FOLDERS 256
#define HOLD_CARD "--hold-card"

// near_card_file() in tools/nativeguest/hook/paths.c goes through them
static void keep_open(const char *folder) {
    static int kept;
    if (kept >= CARD_FOLDERS) return;
    int fd = open(folder, O_PATH | O_DIRECTORY | O_CLOEXEC);
    if (fd < 0) return;
    kept++;
    uint64_t hash = 1469598103934665603ULL;
    for (const char *c = folder; *c; c++) hash = (hash ^ (unsigned char)*c) * 1099511628211ULL;
    char name[64], link[64];
    snprintf(name, sizeof(name), CARD_LIST "/%016llx", (unsigned long long)hash);
    snprintf(link, sizeof(link), "/proc/%d/fd/%d", (int)getpid(), fd);
    unlink(name);
    if (symlink(link, name) != 0) perror(name);
}

static void keep_folders_in(const char *folder) {
    DIR *dir = opendir(folder);
    char below[PATH_MAX];
    for (struct dirent *e; dir && (e = readdir(dir));)
        if (e->d_name[0] != '.' && e->d_type == DT_DIR && (size_t)snprintf(below, sizeof(below), "%s/%s", folder, e->d_name) < sizeof(below))
            keep_open(below);
    if (dir) closedir(dir);
}

static void forget_old_folders(void) {
    DIR *dir = opendir(CARD_LIST);
    for (struct dirent *e; dir && (e = readdir(dir));)
        if (e->d_name[0] != '.') unlinkat(dirfd(dir), e->d_name, 0);
    if (dir) closedir(dir);
}

static int ends_with(const char *s, const char *end) {
    size_t n = strlen(s), e = strlen(end);
    return n > e && !strcmp(s + n - e, end);
}

static void keep_card_folders(void) {
    const char *binds = getenv("DDNATV_BINDS");
    if (!binds) return;
    char *copy = strdup(binds), *save = NULL;
    if (!copy) return;
    mkdir(CARD_LIST, 0700);
    for (char *bind = strtok_r(copy, "|", &save); bind; bind = strtok_r(NULL, "|", &save)) {
        bind[strcspn(bind, ":")] = 0;
        if (!strstr(bind, "/Android/data/")) continue;
        if (ends_with(bind, "/files/programs")) keep_open(bind);
        else if (ends_with(bind, "/files/proton") || ends_with(bind, "/files/caches")) keep_folders_in(bind);
    }
    free(copy);
}

// Until the log writer, which has the other end of [pipe], is gone
static int hold_card(int pipe) {
    char none;
    keep_card_folders();
    while (read(pipe, &none, 1) < 0 && errno == EINTR) {}
    return 0;
}

// Android ends every process with an open folder on a card that is taken out. The session's output must not end with it.
static void start_card_holder(char *self) {
    const char *binds = getenv("DDNATV_BINDS");
    int ends[2];
    forget_old_folders();
    if (!binds || !strstr(binds, "/Android/data/") || pipe2(ends, O_CLOEXEC) != 0) return;
    signal(SIGCHLD, SIG_IGN);
    pid_t pid = fork();
    if (pid == 0) {
        int nowhere = open("/dev/null", O_WRONLY | O_CLOEXEC);
        dup2(ends[0], STDIN_FILENO);
        dup2(nowhere, STDOUT_FILENO);
        dup2(nowhere, STDERR_FILENO);
        close(ends[0]);
        close(ends[1]);
        execl(self, self, HOLD_CARD, (char *)NULL);
        _exit(hold_card(STDIN_FILENO));
    }
    if (pid < 0) close(ends[1]);
    close(ends[0]);
}

int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], HOLD_CARD)) return hold_card(STDIN_FILENO);
    if (argc != 3) return 2;
    char *end;
    errno = 0;
    unsigned long long left = strtoull(argv[2], &end, 10);
    int fd = -1;
    if (errno || *end || argv[2][0] < '0' || argv[2][0] > '9') {
        // Preserve dd's count syntax and the writer path that excludes its tree from snapshots.
        execl("/bin/bash", "bash", "-c",
              "dd=$(command -v gnudd || echo dd)\n"
              "\"$dd\" of=\"$1\" oflag=append conv=notrunc iflag=count_bytes count=\"$2\" bs=65536 status=none\n"
              "exec -a \"$0\" cat >/dev/null", argv[0], argv[1], argv[2], (char *)NULL);
        perror("/bin/bash");
    } else {
        signal(SIGXFSZ, SIG_IGN);
        signal(SIGPIPE, SIG_IGN);
        fd = open(argv[1], O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0666);
        if (fd < 0) perror(argv[1]);
    }
    int failed = fd < 0;
    start_card_holder(argv[0]);
    // Keep draining after the cap or an output failure. Closing stdin would SIGPIPE the session.
    char buf[65536];
    for (;;) {
        if (fd >= 0 && !left) {
            if (close(fd) < 0) failed = 1;
            fd = -1;
        }
        ssize_t n = read(STDIN_FILENO, buf, sizeof(buf));
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) {
            if (n < 0) failed = 1;
            break;
        }
        if (fd < 0) continue;
        size_t count = (unsigned long long)n > left ? (size_t)left : (size_t)n;
        for (size_t at = 0; at < count;) {
            ssize_t written = write(fd, buf + at, count - at);
            if (written < 0 && errno == EINTR) continue;
            if (written <= 0) {
                if (written < 0) perror(argv[1]);
                failed = 1;
                left = 0;
                break;
            }
            at += written;
            left -= written;
        }
    }
    if (fd >= 0 && close(fd) < 0) failed = 1;
    return failed;
}
