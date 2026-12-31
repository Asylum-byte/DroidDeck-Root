from contextlib import contextmanager
import errno
import os
from pathlib import Path
import re
import shlex
import shutil
import subprocess
import tempfile
import unittest

from tools.tests.test_usr2_preload import runner

HOOK_BUILD = Path(__file__).resolve().parents[1] / "nativeguest/build.sh"

PROBE = r"""
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <spawn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

int main(int argc, char **argv) {
  char cwd[4096];
  for (int i = 1; i < argc; i++) {
    struct stat st;
    if (strncmp(argv[i], "env:", 4) == 0) {
      const char *value = getenv(argv[i] + 4);
      printf("%s\t%s\n", argv[i], value ? value : "-");
      continue;
    }
    if (strcmp(argv[i], "sibling-policy") == 0) {
      int fd = open("/mnt/card/bin", O_RDONLY | O_DIRECTORY);
      int can_run = fd >= 0 && faccessat(fd, "tool", X_OK, 0) == 0;
      int removed = fd >= 0 && unlinkat(fd, "discard", 0) == 0;
      int moved = rename("/mnt/card/bin", "/mnt/card/old") == 0 &&
                  rename("/mnt/card/new", "/mnt/card/bin") == 0;
      int replacement = moved && fstatat(fd, "replacement", &st, 0) == 0;
      int child = moved ? openat(fd, "replacement", O_RDONLY) : -1;
      printf("%s\t%d\t%d\t%d\t%d\n", argv[i], can_run, removed, replacement, child >= 0);
      if (child >= 0) close(child);
      if (fd >= 0) close(fd);
      continue;
    }
    if (strncmp(argv[i], "in:", 3) == 0) {
      printf("%s\t%d\n", argv[i], chdir(argv[i] + 3) == 0);
      continue;
    }
    if (strncmp(argv[i], "link:", 5) == 0) {
      char target[8192];
      snprintf(target, sizeof(target), "%s", argv[i] + 5);
      char *path = strchr(target, '|');
      if (path) *path++ = 0;
      errno = 0;
      int made = symlink(target, path);
      printf("%s\t%d\t%d\n", argv[i], made == 0, errno);
      continue;
    }
    if (strncmp(argv[i], "child:", 6) == 0) {
      char *made = strchr(argv[i] + 6, ':') + 1, *path = strchr(made, '|');
      pid_t pid = fork();
      if (pid == 0) {
        *path = 0;
        _exit(symlink(made, path + 1) != 0);
      }
      siginfo_t info = {0};
      int status = 1;
      if (argv[i][6] == 'p') status = waitpid(pid, &status, 0) == pid ? status : 1;
      else if (argv[i][6] == 'w') status = syscall(SYS_wait4, pid, &status, 0, NULL) == pid ? status : 1;
      else if (argv[i][6] == 's') status = syscall(SYS_waitid, P_PID, pid, &info, WEXITED, NULL) == 0 ? info.si_status : 1;
      else status = waitid(P_PID, pid, &info, WEXITED) == 0 ? info.si_status : 1;
      printf("%s\t%d\n", argv[i], status == 0);
      continue;
    }
    if (strncmp(argv[i], "poll:", 5) == 0) {
      int hold[2];
      if (pipe(hold)) return 1;
      pid_t pid = fork();
      if (pid == 0) {
        char end;
        close(hold[1]);
        _exit(read(hold[0], &end, 1) != 0);
      }
      siginfo_t info = {0};
      int polls = 0;
      for (; polls < 5; polls++) {
        long got = argv[i][5] == 'w' ? syscall(SYS_wait4, pid, NULL, WNOHANG, NULL)
                                     : syscall(SYS_waitid, P_PID, pid, &info, WEXITED | WNOHANG, NULL);
        if (got || info.si_pid || access(argv[i] + 7, F_OK)) break;
      }
      printf("%s\t%d\n", argv[i], polls == 5);
      fflush(stdout);
      close(hold[1]);
      waitpid(pid, NULL, 0);
      continue;
    }
    if (strncmp(argv[i], "show:", 5) == 0) {
      const char *path = argv[i] + 5;
      char target[4096] = "", part[4] = "";
      struct statx sx = {0};
      struct stat at;
      int lst = lstat(path, &st) == 0;
      ssize_t n = readlink(path, target, sizeof(target) - 1);
      if (n >= 0) target[n] = 0;
      ssize_t cut = readlink(path, part, sizeof(part));
      int sxt = statx(AT_FDCWD, path, AT_SYMLINK_NOFOLLOW, STATX_BASIC_STATS, &sx) == 0;
      int att = fstatat(AT_FDCWD, path, &at, AT_SYMLINK_NOFOLLOW) == 0;
      errno = 0;
      int fd = open(path, O_RDONLY | O_NOFOLLOW);
      printf("%s\t%d%d%d\t%s\t%ld\t%ld\t%d\n", argv[i], lst && S_ISLNK(st.st_mode) && st.st_size == n,
             sxt && S_ISLNK(sx.stx_mode) && (long long)sx.stx_size == n, att && S_ISLNK(at.st_mode) && at.st_size == n,
             target, (long)n, (long)cut, fd < 0 && errno == ELOOP);
      if (fd >= 0) close(fd);
      continue;
    }
    if (strncmp(argv[i], "real:", 5) == 0) {
      char *real = realpath(argv[i] + 5, NULL);
      printf("%s\t%s\n", argv[i], real ? real : "-");
      free(real);
      continue;
    }
    if (strncmp(argv[i], "write:", 6) == 0) {
      int fd = open(argv[i] + 6, O_WRONLY | O_CREAT, 0644);
      printf("%s\t%d\n", argv[i], fd >= 0 && write(fd, "new", 3) == 3);
      if (fd >= 0) close(fd);
      continue;
    }
    if (strncmp(argv[i], "move:", 5) == 0 || strncmp(argv[i], "drop:", 5) == 0) {
      char from[4096];
      snprintf(from, sizeof(from), "%s", argv[i] + 5);
      char *to = strchr(from, '|');
      if (to) *to++ = 0;
      printf("%s\t%d\n", argv[i], (to ? rename(from, to) : unlink(from)) == 0);
      continue;
    }
    if (strncmp(argv[i], "try:", 4) == 0) {
      char given[4096];
      snprintf(given, sizeof(given), "%s", argv[i] + 4);
      char *rest = given;
      char *op = strsep(&rest, "|"), *path = strsep(&rest, "|"), *to = strsep(&rest, "|");
      struct { unsigned long long flags, mode, resolve; } how = {0};
      struct timespec old[2] = {{1000, 0}, {1000, 0}};
      long done = -1;
      char alias[4160];
      if (!strncmp(op, "fd-", 3)) {
        snprintf(alias, sizeof(alias), "/proc/self/fd/%d/%s", open(path, O_RDONLY | O_DIRECTORY), to);
        path = alias;
        to = NULL;
        op += 3;
      }
      errno = 0;
      if (!strcmp(op, "excl")) done = open(path, O_WRONLY | O_CREAT | O_EXCL, 0644);
      if (!strcmp(op, "exclat")) done = openat(AT_FDCWD, path, O_WRONLY | O_CREAT | O_EXCL, 0644);
      if (!strcmp(op, "read")) done = open(path, O_RDONLY);
      if (!strcmp(op, "dlopen") || !strcmp(op, "dlmopen")) {
        done = (!strcmp(op, "dlopen") ? dlopen(path, RTLD_NOW) : dlmopen(LM_ID_BASE, path, RTLD_NOW)) ? 0 : -1;
        errno = done ? ENOEXEC : 0;
      }
      if (!strcmp(op, "stat-full") || !strcmp(op, "fstatat-full") || !strcmp(op, "statx-full")) {
        int opened[64], used = 0;
        struct rlimit limit;
        struct statx sx;
        getrlimit(RLIMIT_NOFILE, &limit);
        limit.rlim_cur = 64;
        setrlimit(RLIMIT_NOFILE, &limit);
        while (used < 64 && (opened[used] = dup(1)) >= 0) used++;
        if (!strcmp(op, "stat-full")) done = stat(path, &st);
        if (!strcmp(op, "fstatat-full")) done = fstatat(AT_FDCWD, path, &st, 0);
        if (!strcmp(op, "statx-full")) done = statx(AT_FDCWD, path, 0, STATX_BASIC_STATS, &sx);
        int why = errno;
        while (used) close(opened[--used]);
        errno = why;
      }
      if (!strcmp(op, "read-full")) {
        int opened[256], used = 0;
        struct rlimit limit;
        getrlimit(RLIMIT_NOFILE, &limit);
        limit.rlim_cur = 64;
        setrlimit(RLIMIT_NOFILE, &limit);
        while (used < 256 && (opened[used] = dup(1)) >= 0) used++;
        done = stat(path, &st);
        int why = errno;
        while (used) close(opened[--used]);
        errno = why;
      }
      if (!strncmp(op, "fopen-", 6) || !strncmp(op, "freopen-", 8)) {
        FILE *opened = op[0] == 'f' && op[1] == 'o' ? fopen(path, op + 6) : freopen(path, op + 8, fopen("/dev/null", "r"));
        int why = errno;
        done = opened ? dup(fileno(opened)) : -1;
        if (opened) fclose(opened);
        errno = why;
      }
      if (!strcmp(op, "run") || !strcmp(op, "spawn")) {
        extern char **environ;
        char *args[] = {path, "ran", NULL};
        pid_t pid = -1;
        int status = -1, why = 0;
        fflush(stdout);
        if (op[0] == 's') why = posix_spawn(&pid, path, NULL, NULL, args, environ);
        else if ((pid = fork()) == 0) {
          execve(path, args, environ);
          _exit(errno);
        }
        if (!why) waitpid(pid, &status, 0);
        done = why || status ? -1 : 0;
        errno = why ? why : WIFEXITED(status) ? WEXITSTATUS(status) : 255;
      }
      if (!strncmp(op, "spawn-swap", 10) || !strncmp(op, "spawn-from", 10)) {
        extern char **environ;
        char *args[] = {"/bin/still", NULL};
        pid_t pid = 0;
        posix_spawn_file_actions_t actions;
        posix_spawn_file_actions_init(&actions);
        if (op[6] == 'f') posix_spawn_file_actions_addchdir_np(&actions, path);
        posix_spawnattr_t attr;
        struct sched_param param = {0};
        posix_spawnattr_init(&attr);
        if (!strcmp(op, "spawn-from-scheduled")) {
          posix_spawnattr_setflags(&attr, POSIX_SPAWN_SETSCHEDULER);
          posix_spawnattr_setschedpolicy(&attr, SCHED_OTHER);
          posix_spawnattr_setschedparam(&attr, &param);
        }
        int why = posix_spawn_file_actions_addopen(&actions, 1, op[6] == 'f' ? to : path,
                                                      O_WRONLY | O_TRUNC | (!strcmp(op, "spawn-swap") ? O_NOFOLLOW : 0), 0);
        if (!why && op[6] == 's' && rename(to, path) != 0) why = errno;
        fflush(stdout);
        if (!why) why = posix_spawn(&pid, args[0], &actions, &attr, args, environ);
        posix_spawn_file_actions_destroy(&actions);
        posix_spawnattr_destroy(&attr);
        if (!why) waitpid(pid, NULL, 0);
        done = why ? -1 : 0;
        errno = why;
      }
      if (!strncmp(op, "spawn-turn", 10)) {
        extern char **environ;
        char *args[] = {"/bin/still", NULL}, file[4096];
        int from = !strcmp(op, "spawn-turn-from");
        pid_t pid = 0;
        posix_spawn_file_actions_t actions;
        posix_spawn_file_actions_init(&actions);
        snprintf(file, sizeof(file), "%s/file", path);
        int why = from ? posix_spawn_file_actions_addchdir_np(&actions, path) : 0;
        if (!why) why = posix_spawn_file_actions_addopen(&actions, 1, from ? "file" : file,
                                                         O_WRONLY | O_TRUNC | (!strcmp(op, "spawn-turn-nofollow") ? O_NOFOLLOW : 0), 0);
        if (!why && (unlink(path) || symlink(to, path))) why = errno;
        fflush(stdout);
        if (!why) why = posix_spawn(&pid, args[0], &actions, NULL, args, environ);
        posix_spawn_file_actions_destroy(&actions);
        if (!why) waitpid(pid, NULL, 0);
        done = why ? -1 : 0;
        errno = why;
      }
      if (!strcmp(op, "spawn-low") || !strcmp(op, "spawn-onto") || !strcmp(op, "spawn-top")) {
        extern char **environ;
        char *args[] = {"/bin/missing", NULL};
        pid_t pid = 0;
        struct rlimit limit, before;
        posix_spawn_file_actions_t actions;
        posix_spawn_file_actions_init(&actions);
        posix_spawn_file_actions_addchdir_np(&actions, path);
        int next = dup(1);
        close(next);
        int why = posix_spawn_file_actions_addopen(&actions, 1, to, O_WRONLY | O_TRUNC, 0);
        for (int fd = next; !why && fd < next + 4; fd++) {
          if (op[6] == 'o') why = posix_spawn_file_actions_adddup2(&actions, 1, fd);
          else why = posix_spawn_file_actions_addclose(&actions, fd);
        }
        if (!why && op[6] == 't') why = posix_spawn_file_actions_adddup2(&actions, 1, 63);
        getrlimit(RLIMIT_NOFILE, &before);
        limit = before;
        limit.rlim_cur = 64;
        setrlimit(RLIMIT_NOFILE, &limit);
        fflush(stdout);
        if (!why) why = posix_spawn(&pid, args[0], &actions, NULL, args, environ);
        setrlimit(RLIMIT_NOFILE, &before);
        posix_spawn_file_actions_destroy(&actions);
        if (!why) waitpid(pid, NULL, 0);
        done = why ? -1 : 0;
        errno = why;
      }
      if (!strcmp(op, "read-nofollow")) done = open(path, O_RDONLY | O_NOFOLLOW);
      if (!strcmp(op, "empty")) done = open(path, O_WRONLY | O_TRUNC);
      if (!strcmp(op, "fchmodat-full")) {
        struct rlimit limit;
        int opened[64], used = 0;
        getrlimit(RLIMIT_NOFILE, &limit);
        limit.rlim_cur = 64;
        setrlimit(RLIMIT_NOFILE, &limit);
        while (used < 64 && (opened[used] = dup(1)) >= 0) used++;
        done = fchmodat(AT_FDCWD, path, 0600, 0);
        int why = errno;
        while (used) close(opened[--used]);
        errno = why;
      }
      if (!strcmp(op, "rename-full") || !strcmp(op, "exchange-full")) {
        struct rlimit limit;
        int opened[64], used = 0;
        getrlimit(RLIMIT_NOFILE, &limit);
        limit.rlim_cur = 64;
        setrlimit(RLIMIT_NOFILE, &limit);
        while (used < 64 && (opened[used] = dup(1)) >= 0) used++;
        if (!strcmp(op, "rename-full")) done = rename(path, to);
        else done = renameat2(AT_FDCWD, path, AT_FDCWD, to, RENAME_EXCHANGE);
        int why = errno;
        while (used) close(opened[--used]);
        errno = why;
      }
      if (!strcmp(op, "stat")) done = stat(path, &st);
      if (!strcmp(op, "access")) done = access(path, F_OK);
      if (!strncmp(op, "size-", 5)) {
        struct statx sx = {0};
        long long size = -1;
        int dir = to ? open(path, O_RDONLY | O_DIRECTORY) : AT_FDCWD;
        const char *name = to ? to : path;
        errno = 0;
        if (!strcmp(op, "size-stat") && !stat(name, &st)) size = st.st_size;
        if (!strcmp(op, "size-lstat") && !lstat(name, &st)) size = S_ISLNK(st.st_mode) ? st.st_size : -2;
        if (!strcmp(op, "size-fstatat") && !fstatat(dir, name, &st, 0)) size = st.st_size;
        if (!strcmp(op, "size-statx") && !statx(dir, name, 0, STATX_BASIC_STATS, &sx)) size = sx.stx_size;
        if (!strcmp(op, "size-faccessat") && !faccessat(dir, name, F_OK, 0)) size = 0;
        if (!strcmp(op, "size-readlink")) size = readlink(name, given, sizeof(given));
        printf("%s\t%lld\t%d\n", argv[i], size, size < 0 ? errno : 0);
        if (to) close(dir);
        continue;
      }
      if (!strcmp(op, "chdir")) done = chdir(path);
      if (!strcmp(op, "rmdir")) done = rmdir(path);
      if (!strcmp(op, "rmdirat")) done = unlinkat(AT_FDCWD, path, AT_REMOVEDIR);
      if (!strcmp(op, "rename")) done = rename(path, to);
      if (!strcmp(op, "renameat")) done = renameat(AT_FDCWD, path, AT_FDCWD, to);
      if (!strcmp(op, "exchange")) done = renameat2(AT_FDCWD, path, AT_FDCWD, to, RENAME_EXCHANGE);
      if (!strcmp(op, "utimensat")) done = utimensat(AT_FDCWD, path, old, 0);
      if (!strcmp(op, "utimensat-nofollow")) done = utimensat(AT_FDCWD, path, old, AT_SYMLINK_NOFOLLOW);
      if (!strcmp(op, "fchmodat")) done = fchmodat(AT_FDCWD, path, 0600, 0);
      if (!strcmp(op, "fchmodat2")) {
        int (*change)(int, const char *, mode_t, int) = (int (*)(int, const char *, mode_t, int))dlsym(RTLD_DEFAULT, "fchmodat2");
        if (change) done = change(AT_FDCWD, path, 0600, 0);
      }
      if (!strcmp(op, "link-follow")) done = linkat(AT_FDCWD, path, AT_FDCWD, to, AT_SYMLINK_FOLLOW);
      if (!strcmp(op, "link-nofollow")) done = linkat(AT_FDCWD, path, AT_FDCWD, to, 0);
      if (!strcmp(op, "truncate")) done = truncate(path, 0);
      if (!strcmp(op, "truncate-full")) {
        struct rlimit limit;
        int opened[64], used = 0;
        getrlimit(RLIMIT_NOFILE, &limit);
        limit.rlim_cur = 64;
        setrlimit(RLIMIT_NOFILE, &limit);
        while (used < 64 && (opened[used] = dup(1)) >= 0) used++;
        done = truncate(path, 0);
        int why = errno;
        while (used) close(opened[--used]);
        errno = why;
      }
      if (!strcmp(op, "spawn-empty") || !strcmp(op, "spawn-empty-late")) {
        extern char **environ;
        char *args[] = {"/bin/still", NULL};
        pid_t pid = 0;
        posix_spawn_file_actions_t actions;
        posix_spawn_file_actions_init(&actions);
        int why = posix_spawn_file_actions_addopen(&actions, 1, path, O_WRONLY | O_TRUNC, 0);
        if (!why && to && symlink(to, path) != 0) why = errno;
        fflush(stdout);
        if (!why) why = posix_spawn(&pid, args[0], &actions, NULL, args, environ);
        posix_spawn_file_actions_destroy(&actions);
        if (!why) waitpid(pid, NULL, 0);
        done = why ? -1 : 0;
        errno = why;
      }
      if (!strcmp(op, "spawn-down") || !strcmp(op, "spawn-alias") || !strcmp(op, "spawn-own")) {
        extern char **environ;
        char *args[] = {"/bin/still", NULL};
        int down = !strcmp(op, "spawn-down"), why = 0;
        pid_t pid = 0;
        posix_spawn_file_actions_t actions;
        posix_spawn_file_actions_init(&actions);
        if (down) {
          why = posix_spawn_file_actions_addchdir_np(&actions, path);
          if (!why) why = posix_spawn_file_actions_addchdir_np(&actions, to);
        } else {
          int folder = open(path, O_RDONLY | O_DIRECTORY);
          why = folder < 0 ? errno : posix_spawn_file_actions_adddup2(&actions, folder, 63);
          if (!why) why = posix_spawn_file_actions_addopen(&actions, op[6] == 'o' ? 63 : 1, to, O_WRONLY | O_TRUNC, 0);
        }
        fflush(stdout);
        if (!why) why = posix_spawn(&pid, args[0], &actions, NULL, args, environ);
        posix_spawn_file_actions_destroy(&actions);
        if (!why) waitpid(pid, NULL, 0);
        done = why ? -1 : 0;
        errno = why;
      }
      if (!strcmp(op, "openat2-short")) how.resolve = 4;
      if (!strcmp(op, "openat2-nofollow")) how.flags = O_NOFOLLOW;
      if (!strcmp(op, "openat2-nolinks")) how.resolve = 4;
      if (!strcmp(op, "openat2-nomagic")) how.resolve = 2;
      if (!strcmp(op, "openat2-empty")) how.flags = O_WRONLY | O_TRUNC;
      if (!strcmp(op, "path-excl")) done = open(path, O_PATH | O_CREAT | O_EXCL, 0644);
      if (!strcmp(op, "path-itself")) done = open(path, O_PATH | O_NOFOLLOW);
      if (!strncmp(op, "path-", 5) && done > 0) {
        char again[64];
        snprintf(again, sizeof(again), "/proc/self/fd/%ld", done);
        done = open(again, O_RDONLY);
      }
      if (!strcmp(op, "from")) done = openat(open(path, O_RDONLY | O_DIRECTORY), to, O_RDONLY);
      if (!strcmp(op, "from-empty")) done = openat(open(path, O_RDONLY | O_DIRECTORY), to, O_WRONLY | O_TRUNC);
      if (!strncmp(op, "openat2", 7)) done = syscall(437, AT_FDCWD, path, &how, strcmp(op, "openat2-short") ? sizeof(how) : 8);
      int failed = done < 0 ? errno : 0;
      char data[8] = "";
      if (done > 0 && read(done, data, sizeof(data) - 1) < 0) data[0] = 0;
      if (done > 0) close(done);
      printf("%s\t%d\t%s\n", argv[i], failed, data);
      continue;
    }
    if (strncmp(argv[i], "mode:", 5) == 0) {
      char *path = strchr(argv[i], '|');
      printf("%s\t%d\n", argv[i], path && syscall(SYS_fchmodat, AT_FDCWD, path + 1, strtol(argv[i] + 5, NULL, 8)) == 0);
      continue;
    }
    if (strncmp(argv[i], "parent:", 7) == 0) {
      char dir[4096];
      snprintf(dir, sizeof(dir), "%s", argv[i] + 7);
      char *rel = strchr(dir, '|'), *want = NULL;
      if (rel) *rel++ = 0;
      if (rel && (want = strchr(rel, '|'))) *want++ = 0;
      int fd = open(dir, O_RDONLY | O_DIRECTORY);
      struct stat expected;
      int ok = fd >= 0 && fstatat(fd, rel ? rel : "..", &st, 0) == 0 && stat(want ? want : "/", &expected) == 0;
      printf("%s\t%d\n", argv[i], ok && st.st_dev == expected.st_dev && st.st_ino == expected.st_ino);
      if (fd >= 0) close(fd);
      continue;
    }
    if (strncmp(argv[i], "exec-without:", 13) == 0) {
      extern char **environ;
      char *program = strchr(argv[i] + 13, '=');
      if (!program) continue;
      size_t n = 0, len = (size_t)(program++ - (argv[i] + 13));
      while (environ[n]) n++;
      char **env = calloc(n + 1, sizeof(char *));
      size_t used = 0;
      for (size_t k = 0; k < n; k++)
        if (strncmp(environ[k], argv[i] + 13, len) != 0 || environ[k][len] != '=') env[used++] = environ[k];
      char *args[] = {program, "env:DDNATV_BINDS_KERNEL", NULL};
      fflush(stdout);
      pid_t pid = fork();
      if (pid == 0) {
        execve(program, args, env);
        _exit(127);
      }
      waitpid(pid, NULL, 0);
      free(env);
      continue;
    }
    if (strncmp(argv[i], "fork:", 5) == 0) {
      fflush(stdout);
      pid_t pid = fork();
      if (pid == 0) {
        int p[2];
        char path[64], data[8] = "-";
        if (pipe(p) == 0 && write(p[1], "x", 1) == 1 && dup2(p[0], 63) == 63) {
          snprintf(path, sizeof(path), "%s/63", argv[i] + 5);
          int fd = open(path, O_RDONLY);
          ssize_t n = fd >= 0 ? read(fd, data, sizeof(data) - 1) : -1;
          if (n > 0) data[n] = 0;
          if (fd >= 0) close(fd);
        }
        printf("%s\t%s\n", argv[i], data);
        fflush(stdout);
        _exit(0);
      }
      waitpid(pid, NULL, 0);
      continue;
    }
    if (strncmp(argv[i], "cd:", 3) == 0) {
      int ok = chdir(argv[i] + 3) == 0 && getcwd(cwd, sizeof(cwd)) != NULL;
      printf("%s\t%s\n", argv[i], ok ? cwd : "-");
      continue;
    }
    if (strncmp(argv[i], "cdnull:", 7) == 0) {
      char *got = chdir(argv[i] + 7) == 0 ? getcwd(NULL, 0) : NULL;
      printf("%s\t%s\n", argv[i], got ? got : "-");
      free(got);
      continue;
    }
    if (strncmp(argv[i], "realnull:", 9) == 0) {
      char *got = realpath(argv[i] + 9, NULL);
      printf("%s\t%s\n", argv[i], got ? got : "-");
      free(got);
      continue;
    }
    if (strncmp(argv[i], "lstat:", 6) == 0) {
      int ok = lstat(argv[i] + 6, &st) == 0;
      printf("%s\t%d\t%d\n", argv[i], ok, ok && S_ISLNK(st.st_mode));
      continue;
    }
    if (strncmp(argv[i], "at:", 3) == 0) {
      int dfd = open(argv[i] + 3, O_RDONLY | O_DIRECTORY);
      printf("%s\t%d\t%d\n", argv[i], fstatat(AT_FDCWD, argv[i] + 3, &st, 0) == 0, dfd >= 0);
      if (dfd >= 0) close(dfd);
      continue;
    }
    if (strncmp(argv[i], "ls:", 3) == 0) {
      DIR *dir = opendir(argv[i] + 3);
      char names[1024] = "";
      struct dirent *de;
      while (dir && (de = readdir(dir)) != NULL) {
        if (de->d_name[0] == '.') continue;
        if (names[0]) strncat(names, ",", sizeof(names) - strlen(names) - 1);
        strncat(names, de->d_name, sizeof(names) - strlen(names) - 1);
      }
      if (dir) closedir(dir);
      printf("%s\t%s\n", argv[i], dir ? names : "-");
      continue;
    }
    int fd = open(argv[i], O_RDONLY);
    char data[64] = "-";
    if (fd >= 0) {
      ssize_t n = read(fd, data, sizeof(data) - 1);
      data[n > 0 ? n : 0] = 0;
      close(fd);
    }
    printf("%s\t%d\t%s\n", argv[i], stat(argv[i], &st) == 0, data);
  }
  return 0;
}
"""

GAME = "/mnt/library/Some Game"


class NativeHookMountTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.cc, cls.prefix = runner()
        if cls.cc is None:
            raise unittest.SkipTest("no aarch64 compiler and runner")
        cls.tmp = tempfile.TemporaryDirectory()
        tmp = Path(cls.tmp.name)
        cls.hook = tmp / "hook.so"
        subprocess.run(["bash", str(HOOK_BUILD), str(cls.hook), cls.cc], check=True, capture_output=True)
        (tmp / "probe.c").write_text(PROBE)
        subprocess.run([cls.cc, "-O1", "-o", str(tmp / "probe"), str(tmp / "probe.c")], check=True)
        cls.probe = tmp / "probe"
        cls.root = tmp / "root"
        cls.library = tmp / "storage/PC GAMES"
        (cls.root / "etc").mkdir(parents=True)
        (cls.root / "deep/er/est").mkdir(parents=True)
        (cls.root / "linked").symlink_to("deep/er/est")
        (cls.root / "etc/hostname").write_text("rootfs")
        (cls.root / "mnt/library/Some Game").mkdir(parents=True)
        (cls.root / "mnt/library/Some Game/game.txt").write_text("mount point")
        (cls.library / "Some Game").mkdir(parents=True)
        (cls.library / "Some Game/game.txt").write_text("library")
        for name, target in (("native", str(cls.root)), ("guest", "/")):
            devices = cls.root / "pfx" / name / "dosdevices"
            devices.mkdir(parents=True)
            os.symlink(target, devices / "z:")
        relinked = cls.root / "pfx/relinked"
        (relinked / "dosdevices").mkdir(parents=True)
        (relinked / "drive_c").mkdir()
        (relinked / "drive_c/c.txt").write_text("drive c")
        os.symlink(os.path.relpath(cls.root, relinked / "dosdevices"), relinked / "dosdevices/z:")
        os.symlink("../drive_c", relinked / "dosdevices/c:")
        copied = cls.root / "pfx/copied/dosdevices"
        copied.mkdir(parents=True)
        os.symlink("../" * 12 + "..", copied / "z:")
        elsewhere = tmp / "elsewhere"
        (elsewhere / "outside/pfx/dosdevices").mkdir(parents=True)
        (elsewhere / "mnt/library/Some Game").mkdir(parents=True)
        (elsewhere / "mnt/library/Some Game/game.txt").write_text("elsewhere")
        os.symlink("../../..", elsewhere / "outside/pfx/dosdevices/z:")
        os.symlink(str(elsewhere / "outside/pfx"), cls.root / "pfx/outside")
        cls.private = tmp / "private"
        private_pfx = cls.private / "123/pfx/dosdevices"
        private_pfx.mkdir(parents=True)
        os.symlink(os.path.relpath("/", "/mnt/private/123/pfx/dosdevices"), private_pfx / "z:")
        private_copy = cls.private / "456/pfx/dosdevices"
        private_copy.mkdir(parents=True)
        os.symlink("../" * 12 + "..", private_copy / "z:")
        cls.links = tmp / "links"
        (cls.links / "real/sub").mkdir(parents=True)
        (cls.links / "real/sub/file.txt").write_text("deep")
        (cls.links / "real/sub/deeper/more").mkdir(parents=True)
        (cls.links / "real/sub/deeper/more/leaf.txt").write_text("leaf")
        os.symlink("real", cls.links / "dir")
        os.symlink(str(cls.links / "real"), cls.links / "hostdir")
        (cls.links / "real|data").mkdir()
        os.symlink(str(cls.links / "real|data"), cls.links / "barlink")
        os.symlink("/etc/hostname", cls.links / "guest")
        os.symlink("real/sub/file.txt", cls.links / "file")
        os.symlink("/mnt/links/real", cls.links / "real/up")
        (cls.root / "pfx/card/dosdevices").mkdir(parents=True)
        os.symlink("/mnt/links", cls.root / "pfx/card/dosdevices/d:")
        cls.eqlen_src = tmp / "eqsrcdir"
        cls.eqlen_dst = "/" + "d" * (len(str(cls.eqlen_src)) - 1)
        eqlen_pfx = cls.eqlen_src / "123/pfx/dosdevices"
        eqlen_pfx.mkdir(parents=True)
        os.symlink(os.path.relpath("/", f"{cls.eqlen_dst}/123/pfx/dosdevices"), eqlen_pfx / "z:")

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def run_probe(self, *args, binds=None, mounts=None, syscalls=False, table=None, cwd=None):
        if binds is None:
            binds = f"{self.library}:/mnt/library|{self.private}:/mnt/private|{self.eqlen_src}:{self.eqlen_dst}"
        hook_env = {"DDNATV_ROOT": str(self.root), "DDNATV_BINDS": binds, "LD_PRELOAD": str(self.hook)}
        if table is not None:
            hook_env["DDNATV_BINDS_KERNEL"] = table
        if mounts is not None:
            table = Path(self.tmp.name) / f"mountinfo-{len(list(Path(self.tmp.name).glob('mountinfo-*')))}"
            table.write_text("".join(f"{i + 20} 1 0:{i + 40} / {point} rw - {kind} {source} rw\n"
                                     for i, (point, kind, source) in enumerate(mounts)))
            hook_env["DDNATV_MOUNTINFO"] = str(table)
        env = {k: v for k, v in os.environ.items() if k not in ("LD_PRELOAD", "LOCPATH", "GCONV_PATH")}
        if self.prefix:
            cmd = list(self.prefix[:1]) + (["-strace"] if syscalls else []) + list(self.prefix[1:])
            cmd += [arg for key, value in hook_env.items() for arg in ("-E", f"{key}={value}")]
        else:
            if syscalls and not shutil.which("strace"):
                self.skipTest("no strace")
            if syscalls:
                cmd = ["strace", "-f", "-qq", "-e", "trace=openat,readlinkat,newfstatat,fstatat64,statx,unlinkat,renameat"]
                cmd += [arg for key, value in hook_env.items() for arg in ("-E", f"{key}={value}")]
            else:
                cmd = []
                env.update(hook_env)
        out = subprocess.run(cmd + [str(self.probe), *args], env=env, capture_output=True, text=True, timeout=120,
                             cwd=cwd or self.tmp.name)
        self.assertEqual(out.returncode, 0, out.stderr)
        result = {line.split("\t")[0]: line.split("\t")[1:] for line in out.stdout.splitlines()}
        return (result, out.stderr) if syscalls else result

    def bind_table(self, binds, *sources):
        h = 1469598103934665603
        for byte in binds.encode():
            h = ((h ^ byte) * 1099511628211) & 0xFFFFFFFFFFFFFFFF
        return "%016x" % h + "".join("|" + source for source in sources)

    def test_a_bind_source_through_a_link_is_resolved_once_and_handed_to_children(self):
        binds = f"{self.links}/hostdir:/mnt/viahost|{self.links}/hostdir:/mnt/again|/dev:/dev"
        out, log = self.run_probe("cd:/mnt/viahost/sub/", "env:DDNATV_BINDS_KERNEL", binds=binds, syscalls=True)
        self.assertEqual(["/mnt/viahost/sub"], out["cd:/mnt/viahost/sub/"])
        real = os.path.realpath(self.links / "real")
        self.assertEqual([self.bind_table(binds, real, real, "")], out["env:DDNATV_BINDS_KERNEL"])
        self.assertEqual(1, log.count(f'"{self.links}/hostdir"'))

    def needs_a_host_that_starts(self, program):
        try:
            subprocess.run([str(program)], capture_output=True, timeout=60)
        except OSError:
            self.skipTest("the host cannot start the probe's architecture directly")

    def test_a_child_given_the_bind_spec_without_its_table_gets_the_table(self):
        binds = f"{self.links}/hostdir:/mnt/viahost"
        child = self.root / "child-probe"
        subprocess.run([self.cc, "-static", "-O1", "-o", str(child), str(self.probe) + ".c"], check=True)
        self.needs_a_host_that_starts(child)
        out =self.run_probe("exec-without:DDNATV_BINDS_KERNEL=/child-probe", binds=binds)
        self.assertEqual([self.bind_table(binds, os.path.realpath(self.links / "real"))], out["env:DDNATV_BINDS_KERNEL"])

    def test_process_specific_bind_sources_are_not_handed_to_children(self):
        binds = "/proc/self/fd/0:/dev/stdin|/proc/self/fd:/dev/fd|//proc/self/fd/0:/mnt/input"
        out = self.run_probe("env:DDNATV_BINDS_KERNEL", binds=binds)
        self.assertEqual([self.bind_table(binds, "", "", "")], out["env:DDNATV_BINDS_KERNEL"])

    def test_a_bind_source_whose_real_place_holds_the_separator_is_not_handed_to_children(self):
        binds = f"{self.links}/barlink:/mnt/bar"
        out = self.run_probe("cd:/mnt/bar/", "env:DDNATV_BINDS_KERNEL", binds=binds)
        self.assertEqual(["/mnt/bar"], out["cd:/mnt/bar/"])
        self.assertEqual([self.bind_table(binds, "")], out["env:DDNATV_BINDS_KERNEL"])

    def test_a_bind_table_too_long_for_the_environment_is_not_handed_to_children(self):
        far = self.links.joinpath(*["f" * 200] * 9)
        far.mkdir(parents=True, exist_ok=True)
        (far / "marker").write_text("far")
        if not (self.links / "farlink").is_symlink():
            os.symlink(str(far), self.links / "farlink")
        binds = "|".join(f"{self.links}/farlink:/mnt/far{n}" for n in range(80))
        out = self.run_probe("ls:/mnt/far79", "env:DDNATV_BINDS_KERNEL", binds=binds)
        self.assertEqual(["marker"], out["ls:/mnt/far79"])
        self.assertEqual(["-"], out["env:DDNATV_BINDS_KERNEL"])

    def test_a_handed_down_bind_table_is_used_without_looking_the_sources_up(self):
        binds = f"{self.links}/hostdir:/mnt/viahost"
        real = os.path.realpath(self.links / "real")
        table = self.bind_table(binds, real)
        out, log = self.run_probe("cd:/mnt/viahost/sub/", binds=binds, table=table, syscalls=True)
        self.assertEqual(["/mnt/viahost/sub"], out["cd:/mnt/viahost/sub/"])
        self.assertNotIn(f"{self.links}/hostdir", log)

    def test_a_bind_table_for_other_binds_is_ignored(self):
        binds = f"{self.links}/hostdir:/mnt/viahost"
        stale = self.bind_table(f"{self.library}:/mnt/viahost", str(self.library))
        out = self.run_probe("cd:/mnt/viahost/sub/", "env:DDNATV_BINDS_KERNEL", binds=binds, table=stale)
        self.assertEqual(["/mnt/viahost/sub"], out["cd:/mnt/viahost/sub/"])
        self.assertEqual([self.bind_table(binds, os.path.realpath(self.links / "real"))], out["env:DDNATV_BINDS_KERNEL"])

    def readlinks_of(self, log, host):
        return [line for line in log.splitlines()
                if (m := re.search(r'readlinkat\([^,"]*,\s*"([^"]*)"', line)) and m.group(1) == host]

    def test_readlink_lines_match_the_queried_path_only(self):
        host = "/tmp/x/links/guest"
        log = (f'readlinkat(AT_FDCWD, "/proc/self/fd/7", "{host}", 4096) = 18\n'
               f'readlinkat(AT_FDCWD, "{host}", "/etc/hostname", 4095) = 13\n'
               f'123 readlinkat(-100,"{host}",0x7f00,4095) = -1 errno=22\n')
        self.assertEqual(len(self.readlinks_of(log, host)), 2)

    def test_dev_fd_in_a_forked_child_names_the_child_descriptors(self):
        out = self.run_probe("fork:/dev/fd", binds="/proc/self/fd:/dev/fd")
        self.assertEqual(["x"], out["fork:/dev/fd"])

    def test_a_mount_named_through_proc_self_root_reports_its_guest_path(self):
        arg = f"cd:{GAME}/"
        self.assertEqual(self.run_probe(arg, binds=f"/proc/self/root{self.library}:/mnt/library")[arg], [GAME])

    def test_a_proc_mount_that_names_no_process_reports_its_guest_path(self):
        arg = "cd:/mnt/sys/kernel/"
        self.assertEqual(self.run_probe(arg, binds="/proc/self/root/proc/sys:/mnt/sys")[arg], ["/mnt/sys/kernel"])

    def test_private_and_virtual_binds_do_not_read_the_mount_table(self):
        paths = ["/mnt/private/missing", "/mnt/procs/kernel", "/mnt/device/null", "/mnt/system/class"]
        binds = "/data/user/0:/mnt/private|/proc/sys:/mnt/procs|/dev:/mnt/device|/sys:/mnt/system"
        result, trace = self.run_probe(*paths, binds=binds, mounts=[], syscalls=True)
        self.assertEqual(set(paths), set(result))
        self.assertNotIn("mountinfo-", trace)

    def test_drive_link_stored_as_rootfs_path_reaches_the_mount(self):
        path = f"/pfx/native/dosdevices/z:{GAME}/game.txt"
        self.assertEqual(self.run_probe(path)[path], ["1", "library"])

    def test_working_directory_through_a_drive_link_is_the_mount(self):
        arg = f"cd:/pfx/native/dosdevices/z:{GAME}/"
        self.assertEqual(self.run_probe(arg)[arg], [GAME])

    def test_allocated_working_directory_and_real_path_name_a_longer_guest_mount(self):
        guest = "/root/Games/" + "g" * len(str(self.library))
        binds = f"{self.library}:{guest}"
        args = [f"cd:{guest}/Some Game", f"cdnull:{guest}/Some Game", f"realnull:{guest}/Some Game/game.txt"]
        result = self.run_probe(*args, binds=binds)
        self.assertEqual(result[args[0]], [f"{guest}/Some Game"])
        self.assertEqual(result[args[1]], [f"{guest}/Some Game"])
        self.assertEqual(result[args[2]], [f"{guest}/Some Game/game.txt"])

    def test_allocated_working_directory_names_a_shorter_guest_mount(self):
        arg = f"cdnull:{GAME}"
        self.assertEqual(self.run_probe(arg)[arg], [GAME])

    def test_rootfs_path_under_a_mount_point_reaches_the_mount(self):
        path = f"{self.root}{GAME}/game.txt"
        self.assertEqual(self.run_probe(path)[path], ["1", "library"])

    def test_guest_drive_link_is_unchanged(self):
        path = f"/pfx/guest/dosdevices/z:{GAME}/game.txt"
        self.assertEqual(self.run_probe(path)[path], ["1", "library"])

    def test_glibc_locale_and_iconv_data_come_from_the_rootfs(self):
        result = self.run_probe("env:LOCPATH", "env:GCONV_PATH")
        self.assertEqual(result["env:LOCPATH"], [f"{self.root}/usr/lib/locale"])
        self.assertEqual(result["env:GCONV_PATH"], [f"{self.root}/usr/lib/aarch64-linux-gnu/gconv"])

    def test_parent_of_root_stays_at_root(self):
        self.assertEqual(self.run_probe("parent:/")["parent:/"], ["1"])

    def test_parent_of_root_without_mounts_stays_at_root(self):
        self.assertEqual(self.run_probe("parent:/", binds="")["parent:/"], ["1"])

    def test_parent_of_mount_ancestor_is_guest_root(self):
        self.assertEqual(self.run_probe("parent:/mnt")["parent:/mnt"], ["1"])

    def test_parent_walks_from_any_directory_stay_at_root(self):
        cases = ["parent:/etc|../..", "parent:/mnt/library|../../..", "parent:/|../etc/.."]
        self.assertEqual(self.run_probe(*cases), {case: ["1"] for case in cases})

    def test_parent_walk_from_a_linked_mount_ancestor_follows_the_real_directory(self):
        binds = f"{self.library}:/linked/library"
        case = "parent:/linked|../..|/deep"
        self.assertEqual(self.run_probe(case, binds=binds)[case], ["1"])

    def test_absolute_paths_above_root_stay_at_root(self):
        result = self.run_probe("cd:/..", "cd:/etc/../..", "/../etc/hostname")
        self.assertEqual(result["cd:/.."], [str(self.root)])
        self.assertEqual(result["cd:/etc/../.."], [str(self.root)])
        self.assertEqual(result["/../etc/hostname"], ["1", "rootfs"])

    def test_relative_parent_of_cwd_stays_in_guest(self):
        result = self.run_probe("cd:/", "cd:..", "cd:./../..", "../etc/hostname", f"cd:{GAME}", "cd:../..")
        self.assertEqual(result["cd:.."], [str(self.root)])
        self.assertEqual(result["cd:./../.."], [str(self.root)])
        self.assertEqual(result["cd:../.."], [str(self.root / "mnt")])
        self.assertEqual(result["../etc/hostname"], ["1", "rootfs"])

    def test_rootfs_paths_outside_mounts_are_unchanged(self):
        paths = ["/pfx/native/dosdevices/z:/etc/hostname", f"{self.root}/etc/hostname", "/etc/hostname"]
        result = self.run_probe(*paths)
        for path in paths:
            self.assertEqual(result[path], ["1", "rootfs"], path)

    def test_wine_lookup_steps_reach_the_mount(self):
        for pfx in ("/pfx/native", "/pfx/guest", "/pfx/relinked", f"{self.root}/pfx/native", f"{self.root}/pfx/guest",
                    f"{self.root}/pfx/relinked"):
            drive = f"{pfx}/dosdevices/z:"
            args = [f"at:{drive}{GAME}/", f"at:{drive}{GAME}", f"ls:{drive}/mnt/library", f"ls:{drive}{GAME}"]
            result = self.run_probe(*args)
            self.assertEqual(result[args[0]], ["1", "1"], pfx)
            self.assertEqual(result[args[1]], ["1", "1"], pfx)
            self.assertEqual(result[args[2]], ["Some Game"], pfx)
            self.assertEqual(result[args[3]], ["game.txt"], pfx)

    def test_relative_drive_link_reaches_the_mount(self):
        path = f"/pfx/relinked/dosdevices/z:{GAME}/game.txt"
        cd = f"cd:/pfx/relinked/dosdevices/z:{GAME}/"
        result = self.run_probe(path, cd)
        self.assertEqual(result[path], ["1", "library"])
        self.assertEqual(result[cd], [GAME])

    def test_relative_links_outside_mounts_are_unchanged(self):
        paths = ["/pfx/relinked/dosdevices/z:/etc/hostname", "/pfx/relinked/dosdevices/c:/c.txt",
                 f"{self.root}/pfx/relinked/dosdevices/c:/c.txt"]
        result = self.run_probe(*paths)
        self.assertEqual(result[paths[0]], ["1", "rootfs"])
        self.assertEqual(result[paths[1]], ["1", "drive c"])
        self.assertEqual(result[paths[2]], ["1", "drive c"])

    def test_suffix_after_a_relative_link_is_not_collapsed(self):
        path = "/pfx/relinked/dosdevices/z:/mnt/library/missing/../Some Game/game.txt"
        self.assertEqual(self.run_probe(path)[path], ["0", "-"])

    def test_relative_drive_link_climbing_past_the_root_reaches_the_mount(self):
        path = f"/pfx/copied/dosdevices/z:{GAME}/game.txt"
        cd = f"cd:/pfx/copied/dosdevices/z:{GAME}/"
        result = self.run_probe(path, cd)
        self.assertEqual(result[path], ["1", "library"])
        self.assertEqual(result[cd], [GAME])

    def test_relative_link_climbing_past_the_root_stays_in_the_rootfs(self):
        path = "/pfx/copied/dosdevices/z:/etc/hostname"
        self.assertEqual(self.run_probe(path)[path], ["1", "rootfs"])

    def test_relative_link_is_resolved_from_its_real_directory(self):
        path = f"/pfx/outside/dosdevices/z:{GAME}/game.txt"
        self.assertEqual(self.run_probe(path)[path], ["1", "elsewhere"])

    def test_drive_link_in_a_bound_prefix_reaches_the_mount(self):
        path = f"/mnt/private/123/pfx/dosdevices/z:{GAME}/game.txt"
        cd = f"cd:/mnt/private/123/pfx/dosdevices/z:{GAME}/"
        result = self.run_probe(path, cd)
        self.assertEqual(result[path], ["1", "library"])
        self.assertEqual(result[cd], [GAME])

    def test_drive_link_copied_into_a_bound_prefix_reaches_the_mount(self):
        path = f"/mnt/private/456/pfx/dosdevices/z:{GAME}/game.txt"
        cd = f"cd:/mnt/private/456/pfx/dosdevices/z:{GAME}/"
        result = self.run_probe(path, cd)
        self.assertEqual(result[path], ["1", "library"])
        self.assertEqual(result[cd], [GAME])

    def test_drive_link_in_equal_length_bound_prefix_reaches_the_mount(self):
        path = f"{self.eqlen_dst}/123/pfx/dosdevices/z:{GAME}/game.txt"
        cd = f"cd:{self.eqlen_dst}/123/pfx/dosdevices/z:{GAME}/"
        result = self.run_probe(path, cd)
        self.assertEqual(result[path], ["1", "library"])
        self.assertEqual(result[cd], [GAME])

    def test_plain_paths_in_a_mount_reach_their_files(self):
        binds = f"{self.links}:/mnt/links"
        paths = ["/mnt/links/real/sub/file.txt", "/mnt/links/real/sub/../sub/file.txt", "/mnt/links//real/sub/file.txt"]
        result = self.run_probe(*paths, binds=binds)
        for path in paths:
            self.assertEqual(result[path], ["1", "deep"], path)

    def test_links_inside_a_mount_are_followed_in_the_guest_view(self):
        binds = f"{self.links}:/mnt/links"
        paths = {"/mnt/links/dir/sub/file.txt": ["1", "deep"], "/mnt/links/hostdir/sub/file.txt": ["1", "deep"],
                 "/mnt/links/file": ["1", "deep"], "/mnt/links/guest": ["1", "rootfs"],
                 "/mnt/links/real/up/sub/file.txt": ["1", "deep"], "/mnt/links/dir/up/up/sub/file.txt": ["1", "deep"]}
        result = self.run_probe(*paths, binds=binds)
        for path, want in paths.items():
            self.assertEqual(result[path], want, path)

    def test_last_link_in_a_mount_is_seen_by_lstat(self):
        binds = f"{self.links}:/mnt/links"
        cases = {"lstat:/mnt/links/guest": ["1", "1"], "lstat:/mnt/links/dir": ["1", "1"],
                 "lstat:/mnt/links/dir/sub/file.txt": ["1", "0"], "lstat:/mnt/links/real/sub": ["1", "0"],
                 "lstat:/mnt/links/dir/missing": ["0", "0"]}
        result = self.run_probe(*cases, binds=binds)
        for case, want in cases.items():
            self.assertEqual(result[case], want, case)

    def test_links_above_missing_folders_in_a_mount_are_still_followed(self):
        binds = f"{self.links}:/mnt/links"
        paths = {"/mnt/links/real/up/sub/deeper/more/leaf.txt": ["1", "leaf"],
                 "/mnt/links/dir/up/sub/deeper/more/leaf.txt": ["1", "leaf"],
                 "/mnt/links/real/up/no/such/folder/file.txt": ["0", "-"],
                 "/mnt/links/dir/up/sub/no/such/file.txt": ["0", "-"]}
        result = self.run_probe(*paths, binds=binds)
        for path, want in paths.items():
            self.assertEqual(result[path], want, path)

    def test_paths_below_missing_folders_in_a_mount_stay_missing(self):
        binds = f"{self.links}:/mnt/links"
        paths = ["/mnt/links/real/sub/no/such/folder/file.txt", "/mnt/links/real/sub/deeper/no/file.txt",
                 "/mnt/links/no/such/folder", "/mnt/links/real/sub/file.txt/more/deeper",
                 "/mnt/links/real/sub/deeper/more/leaf.txt/x/y"]
        result = self.run_probe(*paths, binds=binds)
        for path in paths:
            self.assertEqual(result[path], ["0", "-"], path)
        self.assertEqual(self.run_probe("/mnt/links/real/sub/deeper/more/leaf.txt", binds=binds)["/mnt/links/real/sub/deeper/more/leaf.txt"], ["1", "leaf"])

    def test_missing_paths_in_a_mount_stay_missing(self):
        binds = f"{self.links}:/mnt/links"
        paths = ["/mnt/links/real/missing", "/mnt/links/dir/missing", "/mnt/links/missing/file.txt",
                 "/mnt/links/real/sub/file.txt/more"]
        result = self.run_probe(*paths, binds=binds)
        for path in paths:
            self.assertEqual(result[path], ["0", "-"], path)

    def links_volume(self):
        real = os.path.realpath(self.links)
        return real, os.path.dirname(real), os.path.basename(real)

    def test_links_in_a_mount_on_a_link_capable_filesystem_are_followed(self):
        real, parent, _ = self.links_volume()
        binds = f"{self.links}:/mnt/links"
        paths = {"/mnt/links/guest": ["1", "rootfs"], "/mnt/links/real/up/sub/file.txt": ["1", "deep"],
                 "/mnt/links/dir/sub/file.txt": ["1", "deep"]}
        tables = [[("/", "ext4", "/dev/root")],
                  [("/", "ext4", "/dev/root"), (parent, "vfat", "/dev/sdb1"), (real, "f2fs", "/dev/sda2")],
                  [("/", "ext4", "/dev/root"), (real, "exfat", "/dev/sdb1"), (f"{real}/real", "ext4", "/dev/sda3")],
                  [("/", "ext4", "/dev/root"), (real, "fuse", "/dev/fuse")],
                  [("/", "ext4", "/dev/root"), ("/mnt/media_rw/other", "exfat", "/dev/sdb1"), (real, "fuse", "/dev/fuse")],
                  [("/", "ext4", "/dev/root"), ("/mnt/media_rw/" + os.path.basename(real), "exfat", "/dev/sdb1"),
                   (real, "fuse", "/dev/sdb9")],
                  [("/", "ext4", "/dev/root"), ("/mnt/media_rw/" + os.path.basename(real), "exfat", "/dev/sdb1"),
                   (real, "fuse", "/dev/fuse")],
                  [("/", "ext4", "/dev/root"), (real, "exfat", "/dev/sdb1"),
                   (f"{real}/real", "ext4", "/dev/" + "x" * 5000)],
                  [("/", "ext4", "/dev/root"), (real, "ext4", "/dev/sda2"), (real, "exfat", "/dev/sdb1")]]
        for table in tables:
            result = self.run_probe(*paths, binds=binds, mounts=table)
            for path, want in paths.items():
                self.assertEqual(result[path], want, (path, table))

    @contextmanager
    def card(self):
        with tempfile.TemporaryDirectory(dir=self.tmp.name) as made:
            card = Path(os.path.realpath(made))
            mark = self.root / "var/lib/ddnatv/card-links"
            versions = card / "game/Kit.framework/Versions/A"
            versions.mkdir(parents=True)
            mark.parent.parent.mkdir(parents=True, exist_ok=True)
            (versions / "Kit").write_text("code")
            (versions / "Resources").mkdir()
            (versions / "Resources/info.txt").write_text("info")
            try:
                yield card, {"binds": f"{card}:/mnt/card",
                             "mounts": [("/", "ext4", "/dev/root"), (str(card), "exfat", "/dev/sdb1")]}
            finally:
                mark.unlink(missing_ok=True)

    KIT = "/mnt/card/game/Kit.framework"
    KIT_LINKS = (f"link:A|{KIT}/Versions/Current", f"link:Versions/Current/Kit|{KIT}/Kit",
                 f"link:Versions/Current/Resources|{KIT}/Resources")

    def test_links_made_on_a_card_that_holds_none_work_in_the_same_and_later_programs(self):
        with self.card() as (card, given):
            look = (f"show:{self.KIT}/Kit", f"show:{self.KIT}/Versions/Current", f"{self.KIT}/Kit",
                    f"{self.KIT}/Resources/info.txt", f"{self.KIT}/Versions/Current/Kit",
                    f"real:{self.KIT}/Kit", f"real:{self.KIT}/Resources/info.txt", f"ls:{self.KIT}/Resources",
                    f"show:{self.KIT}/Versions/A/Kit", f"{self.KIT}/Kit/more", f"{self.KIT}/Versions/Current/missing",
                    f"{card}/game/Kit.framework/Kit", f"{card}/game/Kit.framework/Resources/info.txt")
            made = self.run_probe(*self.KIT_LINKS, *look, **given)
            later = self.run_probe(*look, **given)
            for link in self.KIT_LINKS:
                self.assertEqual(["1", "0"], made[link], link)
            self.assertFalse((card / "game/Kit.framework/Kit").is_symlink())
            for result in (made, later):
                self.assertEqual(["111", "Versions/Current/Kit", "20", "4", "1"], result[look[0]])
                self.assertEqual(["111", "A", "1", "1", "1"], result[look[1]])
                self.assertEqual(["1", "code"], result[look[2]])
                self.assertEqual(["1", "info"], result[look[3]])
                self.assertEqual(["1", "code"], result[look[4]])
                self.assertEqual([f"{self.KIT}/Versions/A/Kit"], result[look[5]])
                self.assertEqual([f"{self.KIT}/Versions/A/Resources/info.txt"], result[look[6]])
                self.assertIn("info.txt", "\t".join(result[look[7]]))
                self.assertEqual(["000", "", "-1", "-1", "0"], result[look[8]])
                self.assertEqual(["0", "-"], result[look[9]])
                self.assertEqual(["0", "-"], result[look[10]])
                self.assertEqual(["1", "code"], result[look[11]])
                self.assertEqual(["1", "info"], result[look[12]])

    def test_links_on_a_card_are_followed_from_the_current_folder_and_a_folder_descriptor(self):
        with self.card() as (_, given):
            self.run_probe(*self.KIT_LINKS, **given)
            result = self.run_probe("in:" + self.KIT, "Kit", "Resources/info.txt", "show:Kit", "real:Kit",
                                    "link:A/Kit|Versions/Straight", "Versions/Straight", "in:Resources", "info.txt",
                                    **given)
            self.assertEqual(["1", "code"], result["Kit"])
            self.assertEqual(["1", "info"], result["Resources/info.txt"])
            self.assertEqual(["111", "Versions/Current/Kit", "20", "4", "1"], result["show:Kit"])
            self.assertEqual([f"{self.KIT}/Versions/A/Kit"], result["real:Kit"])
            self.assertEqual(["1", "0"], result["link:A/Kit|Versions/Straight"])
            self.assertEqual(["1", "code"], result["Versions/Straight"])
            self.assertEqual(["1"], result["in:Resources"])
            self.assertEqual(["1", "info"], result["info.txt"])

    def test_links_on_a_card_can_be_moved_removed_written_through_and_not_made_twice(self):
        with self.card() as (card, given):
            result = self.run_probe(*self.KIT_LINKS, f"link:B|{self.KIT}/Versions/Current", f"write:{self.KIT}/Kit",
                                    f"move:{self.KIT}/Kit|{self.KIT}/Moved", f"{self.KIT}/Moved",
                                    f"drop:{self.KIT}/Resources", f"show:{self.KIT}/Resources",
                                    "link:loop|/mnt/card/loop", "write:/mnt/card/loop", **given)
            self.assertEqual(["0", "17"], result[f"link:B|{self.KIT}/Versions/Current"])
            self.assertEqual(["1"], result[f"write:{self.KIT}/Kit"])
            self.assertEqual("newe", (card / "game/Kit.framework/Versions/A/Kit").read_text())
            self.assertEqual(["1", "newe"], result[f"{self.KIT}/Moved"])
            self.assertEqual(["1"], result[f"drop:{self.KIT}/Resources"])
            self.assertEqual("info", (card / "game/Kit.framework/Versions/A/Resources/info.txt").read_text())
            self.assertEqual("000", result[f"show:{self.KIT}/Resources"][0])
            self.assertEqual(["1", "0"], result["link:loop|/mnt/card/loop"])
            self.assertEqual(["0"], result["write:/mnt/card/loop"])

    def test_a_link_on_a_card_to_a_guest_path_leaves_the_card(self):
        with self.card() as (_, given):
            result = self.run_probe("link:/mnt/card/game|/mnt/card/again", "/mnt/card/again/Kit.framework/Versions/A/Kit",
                                    "show:/mnt/card/again", **given)
            self.assertEqual(["1", "code"], result["/mnt/card/again/Kit.framework/Versions/A/Kit"])
            self.assertEqual("/mnt/card/game", result["show:/mnt/card/again"][1])

    def test_a_card_with_links_works_with_another_installation(self):
        with self.card() as (_, given):
            self.run_probe(*self.KIT_LINKS, **given)
            (self.root / "var/lib/ddnatv/card-links").unlink()
            result = self.run_probe(f"{self.KIT}/Kit", **given)
            self.assertEqual(["1", "code"], result[f"{self.KIT}/Kit"])

    def try_all(self, wanted, *before, **given):
        result = self.run_probe(*before, *wanted, **given)
        self.assertEqual(wanted, {case: (int(result[case][0]), result[case][1]) for case in wanted})
        return result

    def test_links_on_a_card_refuse_an_exclusive_create(self):
        with self.card() as (card, given):
            self.try_all({f"try:excl|{self.KIT}/Kit": (17, ""), f"try:exclat|{self.KIT}/Kit": (17, ""),
                          "try:excl|/mnt/card/dangling": (17, ""), "try:excl|/mnt/card/fresh": (0, "")},
                         *self.KIT_LINKS, "link:nowhere|/mnt/card/dangling", **given)
            self.assertFalse((card / "nowhere").exists())
            self.assertEqual("code", (card / "game/Kit.framework/Versions/A/Kit").read_text())

    def test_links_on_a_card_refuse_an_exclusive_create_through_a_program_s_root(self):
        with self.card() as (card, given):
            view = {"DDNATV_ROOT": str(self.root), "DDNATV_BINDS": given["binds"]}
            other = subprocess.Popen(["sleep", "60"], env={"PATH": os.environ["PATH"], **view})
            self.addCleanup(other.wait)
            self.addCleanup(other.kill)
            root = f"/proc/{other.pid}/root"
            self.try_all({f"try:excl|{root}/mnt/card/dangling": (17, ""), f"try:exclat|{root}/mnt/card/dangling": (17, ""),
                          f"try:excl|{root}{self.KIT}/Kit": (17, ""), f"try:read|{root}{self.KIT}/Kit": (0, "code"),
                          f"try:excl|{root}/mnt/card/fresh": (0, "")},
                         *self.KIT_LINKS, "link:nowhere|/mnt/card/dangling", **given)
            self.assertFalse((card / "nowhere").exists())
            self.assertTrue((card / "fresh").exists())

    def test_a_folder_link_on_a_card_is_followed_from_a_descriptor_s_own_path(self):
        with self.card() as (card, given):
            info = (card / "game/Kit.framework/Versions/A/Resources/info.txt").read_text()
            self.try_all({f"try:fd-read|{self.KIT}|Resources/info.txt": (0, info),
                          f"try:fd-read|{self.KIT}|Versions/Current/Kit": (0, "code"),
                          f"try:fd-read|{self.KIT}|Versions/Current/chain": (0, "code"),
                          f"try:fd-read-nofollow|{self.KIT}|Resources/info.txt": (0, info),
                          f"try:fd-stat|{self.KIT}|Resources/info.txt": (0, ""),
                          f"try:fd-stat|{self.KIT}|Resources/missing": (errno.ENOENT, ""),
                          f"try:fd-stat|{self.KIT}|Versions/A/Kit/more": (errno.ENOTDIR, ""),
                          f"try:fd-truncate|{self.KIT}|Versions/Current/Kit": (0, "")},
                         *self.KIT_LINKS, f"link:Kit|{self.KIT}/Versions/A/chain", **given)
            self.assertEqual("", (card / "game/Kit.framework/Versions/A/Kit").read_text())

    def test_a_plain_file_of_a_card_link_s_size_is_changed_without_a_free_descriptor(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            for op in ("fchmodat-full", "truncate-full"):
                with self.subTest(op):
                    plain = self.root / "plain-of-that-size"
                    plain.write_bytes(b"x" * 4111)
                    plain.chmod(0o644)
                    self.addCleanup(plain.unlink, missing_ok=True)
                    case = f"try:{op}|plain-of-that-size"
                    self.assertEqual(["0", ""], self.run_probe("in:/", case, **given)[case])
                    self.assertEqual({"fchmodat-full": (4111, 0o600), "truncate-full": (0, 0o644)}[op],
                                     (plain.stat().st_size, plain.stat().st_mode & 0o777))
            near = self.run_probe(f"in:{self.KIT}", "try:truncate-full|Kit", **given)
            self.assertEqual([str(errno.EMFILE), ""], near["try:truncate-full|Kit"])

    def test_new_streams_refuse_the_name_of_a_link_on_a_card(self):
        with self.card() as (card, given):
            self.try_all({f"try:{op}|{path}": (17, "") for op in ("fopen-wx", "freopen-wx")
                          for path in (f"{self.KIT}/Kit", "/mnt/card/dangling")} | {"try:fopen-wx|/mnt/card/fresh": (0, "")},
                         *self.KIT_LINKS, "link:nowhere|/mnt/card/dangling", **given)
            self.assertFalse((card / "nowhere").exists())
            self.assertEqual("code", (card / "game/Kit.framework/Versions/A/Kit").read_text())

    def test_streams_opened_for_reading_follow_a_link_on_a_card(self):
        with self.card() as (card, given):
            self.try_all({f"try:{op}|{self.KIT}/Kit": (0, "code") for op in ("fopen-rx", "fopen-r+x", "freopen-rx", "freopen-r+x")},
                         *self.KIT_LINKS, **given)

    def test_a_card_from_another_installation_shows_its_links_to_the_first_call(self):
        first = {f"try:rename|{self.KIT}/Resources/|/mnt/card/taken": (20, ""), f"try:rmdir|{self.KIT}/Resources/": (20, ""),
                 f"try:openat2|{self.KIT}/Kit": (0, "code"), f"try:openat2-nolinks|{self.KIT}/Kit": (40, ""),
                 f"try:utimensat|{self.KIT}/Kit": (0, ""), f"try:truncate|{self.KIT}/Kit": (0, "")}
        for case, wanted in first.items():
            with self.subTest(case), self.card() as (card, given):
                self.run_probe(*self.KIT_LINKS, **given)
                (self.root / "var/lib/ddnatv/card-links").unlink()
                link = card / "game/Kit.framework/Kit"
                before = (link.read_bytes(), link.stat().st_mtime_ns)
                self.try_all({case: wanted}, **given)
                self.assertEqual(before, (link.read_bytes(), link.stat().st_mtime_ns))

    def test_a_card_is_looked_up_again_when_the_mounts_could_not_be_read(self):
        with self.card() as (_, given):
            self.run_probe(*self.KIT_LINKS, **given)
            result = self.run_probe(f"try:read-full|{self.KIT}/Kit", f"show:{self.KIT}/Kit", f"{self.KIT}/Kit", **given)
            self.assertEqual("Versions/Current/Kit", result[f"show:{self.KIT}/Kit"][1])
            self.assertEqual(["1", "code"], result[f"{self.KIT}/Kit"])

    def static_program(self, code="int main(int argc, char **argv) { return argc == 2 ? 0 : 9; }\n", built=None):
        source = Path(self.tmp.name) / "still.c"
        source.write_text(code)
        (self.root / "bin").mkdir(exist_ok=True)
        built = built or self.root / "bin/still"
        subprocess.run([self.cc, "-static", "-O1", "-o", str(built), str(source)], check=True)
        self.needs_a_host_that_starts(built)
        return built

    def test_programs_started_through_a_link_on_a_card_run(self):
        with self.card() as (card, given):
            shutil.copy(self.static_program(), card / "still")
            (card / "script").write_text("#!/bin/still\n")
            (card / "script").chmod(0o755)
            wanted = {f"try:{op}|/mnt/card/{name}": (0, "") for op in ("run", "spawn") for name in ("still", "still-link")}
            self.try_all(wanted, "link:still|/mnt/card/still-link", "link:script|/mnt/card/script-link", **given)
            same = self.run_probe(*(f"try:{op}|/mnt/card/{name}" for op in ("run", "spawn") for name in ("script", "script-link")), **given)
            for op in ("run", "spawn"):
                self.assertEqual(["9", ""], same[f"try:{op}|/mnt/card/script"])
                self.assertEqual(["9", ""], same[f"try:{op}|/mnt/card/script-link"])

    def test_a_script_started_by_an_android_program_through_a_link_on_a_card_is_named_by_its_own_file(self):
        with self.card() as (card, given):
            self.static_program('#include <stdio.h>\nint main(int argc, char **argv) { FILE *f = argc == 3 ? fopen(argv[1], "r") : 0; return f && fgetc(f) == '
                                "'#' ? 0 : 9; }\n", card / "reader")
            (card / "tool").write_text("#!/proc/self/cwd/reader\n")
            (card / "tool").chmod(0o755)
            (self.root / "to-tool").symlink_to("/mnt/card/tool-link")
            self.addCleanup((self.root / "to-tool").unlink)
            self.try_all({f"try:{op}|{path}": (0, "") for op in ("run", "spawn") for path in ("/mnt/card/tool", "/mnt/card/tool-link", "/to-tool")},
                         "link:tool|/mnt/card/tool-link", cwd=card, **given)

    def test_programs_started_through_a_link_elsewhere_that_leads_to_a_link_on_a_card_run(self):
        with self.card() as (card, given):
            shutil.copy(self.static_program(), card / "still")
            (card / "bin").mkdir()
            shutil.copy(card / "still", card / "bin/still")
            links = {"outer-guest": "/mnt/card/still-link", "outer-host": str(card / "still-link"),
                     "outer-folder": "/mnt/card/bin-link"}
            for name, target in links.items():
                (self.root / name).symlink_to(target)
            try:
                paths = ("/outer-guest", "/outer-host", "/outer-folder/still")
                self.try_all({f"try:{op}|{path}": (0, "") for op in ("run", "spawn") for path in paths},
                             "link:still|/mnt/card/still-link", "link:bin|/mnt/card/bin-link", **given)
            finally:
                for name in links:
                    (self.root / name).unlink(missing_ok=True)

    def test_a_program_that_cannot_start_is_reported_whatever_its_file_actions_close(self):
        with self.card() as (_, given):
            self.run_probe(*self.KIT_LINKS, **given)
            self.try_all({f"try:{op}|{self.KIT}|Kit": (errno.ENOENT, "") for op in ("spawn-low", "spawn-onto", "spawn-top")}, **given)

    def test_openat2_treats_links_on_a_card_as_links(self):
        with self.card() as (_, given):
            self.try_all({f"try:openat2|{self.KIT}/Kit": (0, "code"),
                          f"try:openat2-nofollow|{self.KIT}/Kit": (40, ""),
                          f"try:openat2-nofollow|{self.KIT}/Versions/A/Kit": (0, "code"),
                          f"try:openat2-nolinks|{self.KIT}/Kit": (40, ""),
                          f"try:openat2-nolinks|{self.KIT}/Versions/Current/Kit": (40, "")}, *self.KIT_LINKS, **given)
            plain = f"try:openat2-nolinks|{self.KIT}/Versions/A/Kit"
            self.assertIn(self.run_probe(plain, **given)[plain], (["0", "code"], [str(errno.ENOSYS), ""]))

    def test_links_on_a_card_that_only_lead_to_each_other_report_a_loop(self):
        with self.card() as (_, given):
            paths = ("/mnt/card/self", "/mnt/card/one", "/mnt/card/one/more")
            self.try_all({f"try:{op}|{path}": (40, "") for op in ("read", "stat", "access", "chdir", "openat2")
                          for path in paths},
                         "link:self|/mnt/card/self", "link:two|/mnt/card/one", "link:one|/mnt/card/two", **given)

    def test_links_made_by_a_child_work_in_the_program_that_waited_for_it(self):
        for wait in ("p", "i", "w", "s"):
            for before in ("/first", f"{self.KIT}/Versions/A/Kit"):
                with self.subTest(wait=wait, before=before), self.card() as (_, given):
                    link = f"child:{wait}:A|{self.KIT}/Versions/Current"
                    result = self.run_probe(before, link, f"in:{self.KIT}/Versions/Current", "Kit", **given)
                    self.assertEqual(["1"], result[link])
                    self.assertEqual(["1"], result[f"in:{self.KIT}/Versions/Current"])
                    self.assertEqual(["1", "code"], result["Kit"])

    def test_a_link_made_by_a_later_child_works_after_another_child_made_none(self):
        for wait in ("p", "i", "w", "s"):
            with self.subTest(wait=wait), self.card() as (_, given):
                plain = f"{self.KIT}/Versions/A/Kit"
                result = self.run_probe(plain, f"child:{wait}:A|/elsewhere/none", plain,
                                        f"child:{wait}:A|{self.KIT}/Versions/Current", f"{self.KIT}/Versions/Current/Kit",
                                        **given)
                self.assertEqual(["1", "code"], result[f"{self.KIT}/Versions/Current/Kit"])

    def test_a_link_reached_through_another_link_leads_from_its_real_folder(self):
        with self.card() as (card, given):
            (card / "real/sub").mkdir(parents=True)
            (card / "real/target").write_text("right")
            (card / "target").write_text("wrong")
            result = self.run_probe("link:real/sub|/mnt/card/alias", "link:../target|/mnt/card/real/sub/pick",
                                    "/mnt/card/alias/pick", "write:/mnt/card/alias/pick", **given)
            self.assertEqual("right"[:len(result["/mnt/card/alias/pick"][1])], result["/mnt/card/alias/pick"][1])
            self.assertEqual("wrong", (card / "target").read_text())
            self.assertTrue((card / "real/target").read_text().startswith("new"))

    def test_times_and_modes_set_through_a_link_on_a_card_reach_its_target(self):
        with self.card() as (card, given):
            target, link = card / "game/Kit.framework/Versions/A/Kit", card / "game/Kit.framework/Kit"
            self.try_all({f"try:utimensat-nofollow|{self.KIT}/Kit": (0, "")}, *self.KIT_LINKS, **given)
            self.assertEqual(1000, int(link.stat().st_mtime))
            self.assertNotEqual(1000, int(target.stat().st_mtime))
            link_mode = link.stat().st_mode
            self.try_all({f"try:utimensat|{self.KIT}/Kit": (0, ""), f"try:fchmodat|{self.KIT}/Kit": (0, "")}, **given)
            self.assertEqual(1000, int(target.stat().st_mtime))
            self.assertEqual(0o600, target.stat().st_mode & 0o777)
            self.assertEqual(link_mode, link.stat().st_mode)

    def test_fchmodat2_through_a_link_on_a_card_reaches_its_target(self):
        with self.card() as (card, given):
            target, link = card / "game/Kit.framework/Versions/A/Kit", card / "game/Kit.framework/Kit"
            self.run_probe(*self.KIT_LINKS, **given)
            link_mode = link.stat().st_mode
            self.try_all({f"try:fchmodat2|{self.KIT}/Kit": (0, "")}, **given)
            self.assertEqual(0o600, target.stat().st_mode & 0o777)
            self.assertEqual(link_mode, link.stat().st_mode)

    def test_a_hard_link_to_a_link_on_a_card_follows_it_only_when_asked(self):
        with self.card() as (card, given):
            kit = card / "game/Kit.framework"
            self.try_all({f"try:link-follow|{self.KIT}/Kit|{self.KIT}/followed": (0, ""),
                          f"try:link-nofollow|{self.KIT}/Kit|{self.KIT}/kept": (0, "")}, *self.KIT_LINKS, **given)
            self.assertEqual("code", (kit / "followed").read_text())
            self.assertEqual((kit / "Kit").read_bytes(), (kit / "kept").read_bytes())

    def test_a_hard_link_to_a_link_on_a_card_is_refused_on_another_filesystem(self):
        if not os.access("/dev/shm", os.W_OK | os.X_OK):
            self.skipTest("needs a second filesystem")
        with self.card() as (card, given), tempfile.TemporaryDirectory(dir="/dev/shm") as other:
            if os.stat(card).st_dev == os.stat(other).st_dev:
                self.skipTest("needs a second filesystem")
            given["binds"] += f"|{other}:/mnt/other"
            given["mounts"].append((other, "tmpfs", "tmpfs"))
            self.run_probe(*self.KIT_LINKS, **given)
            link = card / "game/Kit.framework/Kit"
            marker = link.read_bytes()
            self.try_all({f"try:link-nofollow|{self.KIT}/Kit|/mnt/other/kept": (errno.EXDEV, ""),
                          f"try:link-follow|{self.KIT}/Kit|/mnt/other/followed": (0, "")}, **given)
            self.assertEqual(["followed"], os.listdir(other))
            self.assertEqual("code", (Path(other) / "followed").read_text())
            self.assertEqual(marker, link.read_bytes())
            shown = self.run_probe(f"show:{self.KIT}/Kit", **given)
            self.assertEqual("Versions/Current/Kit", shown[f"show:{self.KIT}/Kit"][1])

    def test_openat2_with_a_short_structure_is_refused_as_one(self):
        with self.card() as (_, given):
            result = self.run_probe(*self.KIT_LINKS, f"in:{self.KIT}", "try:openat2-short|Kit", **given)
            self.assertEqual([str(errno.EINVAL), ""], result["try:openat2-short|Kit"])

    def test_a_path_below_a_looping_link_moves_and_removes_nothing(self):
        with self.card() as (_, given):
            kept = self.root / "kept"
            kept.write_text("kept")
            try:
                result = self.try_all({"try:rename|/mnt/card/self/child|/kept": (40, ""),
                                       "try:renameat|/mnt/card/self/child|/kept": (40, ""),
                                       "try:rename|/kept|/mnt/card/self/child": (40, "")},
                                      "link:self|/mnt/card/self", "drop:/mnt/card/self/child", **given)
                self.assertEqual(["0"], result["drop:/mnt/card/self/child"])
                self.assertEqual("kept", kept.read_text())
                self.assertTrue((self.root / "var/lib/ddnatv/card-links").is_symlink())
            finally:
                kept.unlink(missing_ok=True)

    def test_links_on_a_card_work_when_another_folder_of_it_is_mounted_later(self):
        for made, later in (("library", "library/Games"), ("library/Games", "library")):
            with self.subTest(made=made), self.card() as (card, given):
                (card / "library/Games/kit").mkdir(parents=True)
                (card / "library/Games/kit/file").write_text("code")
                inside = {"library": "Games/kit/alias", "library/Games": "kit/alias"}
                given["binds"] = f"{card / made}:/mnt/card"
                self.run_probe(f"link:file|/mnt/card/{inside[made]}", **given)
                given["binds"] = f"{card / later}:/mnt/other"
                result = self.run_probe(f"/mnt/other/{inside[later]}", f"show:/mnt/other/{inside[later]}", **given)
                self.assertEqual(["1", "code"], result[f"/mnt/other/{inside[later]}"])
                self.assertEqual("file", result[f"show:/mnt/other/{inside[later]}"][1])

    def test_a_link_on_a_card_named_with_a_slash_is_no_folder_to_remove_or_move(self):
        with self.card() as (card, given):
            result = self.try_all({f"try:rmdir|{self.KIT}/Resources/": (20, ""),
                                   f"try:rmdirat|{self.KIT}/Resources/": (20, ""),
                                   f"try:rename|{self.KIT}/Resources/|/mnt/card/taken": (20, ""),
                                   f"try:renameat|{self.KIT}/Resources//|/mnt/card/taken": (20, ""),
                                   "try:rmdir|/mnt/card/empty/": (0, "")},
                                  *self.KIT_LINKS, "link:game|/mnt/card/again",
                                  **self.with_folder(card / "empty", given))
            self.assertEqual(["1", "0"], result["link:game|/mnt/card/again"])
            self.assertTrue((card / "game/Kit.framework/Versions/A/Resources/info.txt").exists())
            self.assertFalse((card / "empty").exists())

    def with_folder(self, folder, given):
        folder.mkdir()
        return given

    def test_links_keep_working_when_moved_to_another_mount_of_the_same_card(self):
        for op in ("rename", "renameat", "exchange"):
            with self.subTest(op), self.card() as (card, given):
                first, second = card / "first", card / "second"
                (first / "tree").mkdir(parents=True)
                (second / "tree").mkdir(parents=True)
                (first / "tree/file").write_text("first")
                given["binds"] = f"{first}:/mnt/first|{second}:/mnt/second"
                given["mounts"] = [("/", "ext4", "/dev/root"), (str(card), "exfat", "/dev/sdb1")]
                target = "/mnt/second/tree" if op == "exchange" else "/mnt/second/moved"
                self.try_all({f"try:{op}|/mnt/first/tree|{target}": (0, "")}, "link:file|/mnt/first/tree/alias", **given)
                result = self.run_probe(f"{target}/alias", f"show:{target}/alias", **given)
                self.assertEqual(["1", "first"], result[f"{target}/alias"])
                self.assertEqual("file", result[f"show:{target}/alias"][1])

    def test_links_keep_working_when_moved_through_a_system_link_into_another_mount(self):
        outer = self.root / "to-second"
        for op in ("rename", "renameat", "exchange"):
            with self.subTest(op), self.card() as (card, given):
                first, second = card / "first", card / "second"
                (first / "tree").mkdir(parents=True)
                (second / "tree").mkdir(parents=True)
                (first / "tree/file").write_text("first")
                given["binds"] = f"{first}:/mnt/first|{second}:/mnt/second"
                given["mounts"] = [("/", "ext4", "/dev/root"), (str(first), "exfat", "/dev/sdb1"),
                                   (str(second), "exfat", "/dev/sdb1")]
                name = "tree" if op == "exchange" else "moved"
                outer.symlink_to(second)
                try:
                    self.try_all({f"try:{op}|/mnt/first/tree|/to-second/{name}": (0, "")},
                                 "link:file|/mnt/first/tree/alias", **given)
                finally:
                    outer.unlink()
                alias = f"/mnt/second/{name}/alias"
                result = self.run_probe(alias, f"show:{alias}", **given)
                self.assertEqual(["1", "first"], result[alias])
                self.assertEqual("file", result[f"show:{alias}"][1])

    def test_a_move_whose_folders_cannot_be_looked_up_is_refused_only_on_a_card(self):
        with self.card() as (card, given):
            first, second = card / "first", card / "second"
            (first / "tree").mkdir(parents=True)
            (second / "tree").mkdir(parents=True)
            (first / "tree/file").write_text("first")
            given["binds"] = f"{first}:/mnt/first|{second}:/mnt/second"
            given["mounts"] = [("/", "ext4", "/dev/root"), (str(first), "exfat", "/dev/sdb1"),
                               (str(second), "exfat", "/dev/sdb1")]
            on_card = {"try:rename-full|/mnt/first/tree|/mnt/second/moved": (24, ""),
                       "try:exchange-full|/mnt/first/tree|/mnt/second/tree": (24, ""),
                       "try:exchange-full|/mnt/second/tree|/mnt/first/tree": (24, ""),
                       "try:rename-full|/mnt/first/gone|/mnt/second/moved": (2, "")}
            self.try_all(on_card, "link:file|/mnt/first/tree/alias", **given)
            self.try_all({"try:rename-full|/mnt/first/tree|/mnt/second/moved": (24, "")}, **given)
            self.assertTrue((first / "tree/alias").exists())
            self.assertFalse((second / "moved").exists())
            other = Path("/dev/shm")
            if os.access(other, os.W_OK | os.X_OK) and other.stat().st_dev != card.stat().st_dev:
                with tempfile.TemporaryDirectory(dir=other) as elsewhere:
                    (Path(elsewhere) / "a").write_text("a")
                    self.try_all({"try:rename-full|/mnt/other/a|/mnt/other/b": (0, "")},
                                 **{**given, "binds": f"{given['binds']}|{elsewhere}:/mnt/other"})
                    self.assertEqual("a", (Path(elsewhere) / "b").read_text())

    def test_links_stay_on_the_card_when_the_new_place_would_not_know_them(self):
        with self.card() as (card, given):
            (card / "tree").mkdir()
            (card / "file").write_text("file")
            (card / "plain").write_text("plain")
            outside = self.root / "outside"
            outside.mkdir()
            self.addCleanup(shutil.rmtree, outside)
            refused = {f"try:{op}|/mnt/card/{name}|/outside/{name}": (errno.EXDEV, "")
                       for op, name in (("rename", "tree"), ("renameat", "alias"), ("link-nofollow", "alias"))}
            refused["try:rename-full|/mnt/card/alias|/outside/alias"] = (errno.EMFILE, "")
            self.try_all({**refused, "try:rename|/mnt/card/plain|/outside/plain": (0, "")},
                         "link:file|/mnt/card/alias", **given)
            self.assertEqual(["plain"], os.listdir(outside))
            self.assertEqual("plain", (outside / "plain").read_text())

    def test_a_new_link_brings_back_a_card_mark_that_was_deleted(self):
        with self.card() as (card, given):
            (card / "file").write_text("file")
            self.run_probe("link:file|/mnt/card/first", "drop:/mnt/card/.droiddeck-links",
                           "link:file|/mnt/card/second", **given)
            self.assertTrue((card / ".droiddeck-links").exists())
            result = self.run_probe("/mnt/card/first", "/mnt/card/second", **given)
            self.assertEqual(["1", "file"], result["/mnt/card/first"])
            self.assertEqual(["1", "file"], result["/mnt/card/second"])

    def test_a_card_from_another_installation_works_from_its_current_folder(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            (self.root / "var/lib/ddnatv/card-links").unlink()
            result = self.run_probe("Kit", "Resources/info.txt", cwd=card / "game/Kit.framework", **given)
            self.assertEqual(["1", "code"], result["Kit"])
            self.assertEqual(["1", "info"], result["Resources/info.txt"])

    def test_a_card_from_another_installation_works_from_any_folder(self):
        for bound in ("", "game"):
            with self.subTest(bound), self.card() as (card, given):
                self.run_probe(*self.KIT_LINKS, **given)
                mark = self.root / "var/lib/ddnatv/card-links"
                mark.unlink()
                given["binds"] = f"{card / bound}:/mnt/card"
                kit = self.KIT.replace("/game", "") if bound else self.KIT
                result = self.run_probe(f"{kit}/Kit", f"show:{kit}/Kit", **given)
                self.assertEqual(["1", "code"], result[f"{kit}/Kit"])
                self.assertEqual("Versions/Current/Kit", result[f"show:{kit}/Kit"][1])
                self.assertTrue(mark.is_symlink())

    def test_a_card_from_another_installation_works_through_a_system_link(self):
        outer = self.root / "to-card"
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            (self.root / "var/lib/ddnatv/card-links").unlink()
            outer.symlink_to(card)
            try:
                alias = "/to-card/game/Kit.framework/Kit"
                result = self.run_probe(alias, f"show:{alias}", **given)
            finally:
                outer.unlink()
            self.assertEqual(["1", "code"], result[alias])
            self.assertEqual("Versions/Current/Kit", result[f"show:{alias}"][1])

    def test_only_the_first_program_of_a_launch_looks_for_cards_from_another_installation(self):
        with self.card() as (card, given):
            (card / ".droiddeck-links").write_text("")
            mark = self.root / "var/lib/ddnatv/card-links"
            self.run_probe("env:HOME", table=self.bind_table(given["binds"], str(card)), **given)
            self.assertFalse(os.path.lexists(mark))
            self.run_probe("env:HOME", **given)
            self.assertTrue(mark.is_symlink())

    def test_a_move_into_a_mount_that_would_not_know_the_links_is_refused(self):
        with self.card() as (card, given):
            first, second = card / "first", card / "second"
            (first / "tree").mkdir(parents=True)
            second.mkdir()
            given["binds"] = f"{first}:/mnt/first|{second}:/mnt/second"
            given["mounts"] = [("/", "ext4", "/dev/root"), (str(first), "exfat", "/dev/sdb1"),
                               (str(second), "ext4", "/dev/sdb2")]
            self.try_all({"try:rename|/mnt/first/tree|/mnt/second/moved": (errno.EXDEV, "")},
                         "link:file|/mnt/first/tree/alias", **given)
            self.assertTrue((first / "tree/alias").exists())
            self.assertFalse((second / "moved").exists())

    def test_a_marked_card_works_where_the_system_folder_cannot_be_written(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            mark = self.root / "var/lib/ddnatv/card-links"
            mark.unlink()
            mark.parent.chmod(0o500)
            try:
                if os.access(mark.parent, os.W_OK):
                    self.skipTest("needs a folder that refuses writes")
                result = self.run_probe("Kit", "show:Kit", cwd=card / "game/Kit.framework", **given)
                self.assertFalse(os.path.lexists(mark))
            finally:
                mark.parent.chmod(0o700)
            self.assertEqual(["1", "code"], result["Kit"])
            self.assertEqual("Versions/Current/Kit", result["show:Kit"][1])

    def test_a_link_elsewhere_that_leads_to_a_link_on_a_card_is_followed_to_the_file(self):
        with self.card() as (card, given):
            kit = card / "game/Kit.framework"
            outer = self.root / "to-kit"
            outer.symlink_to(f"{self.KIT}/Kit")
            try:
                self.run_probe(*self.KIT_LINKS, **given)
                marker = (kit / "Kit").read_bytes()
                before = (kit / "Kit").stat().st_mtime_ns
                self.try_all({"try:openat2|/to-kit": (0, "code"), "try:openat2-nofollow|/to-kit": (40, ""),
                              "try:openat2-nolinks|/to-kit": (40, ""), "try:utimensat|/to-kit": (0, "")}, **given)
                self.assertEqual(1000, (kit / "Versions/A/Kit").stat().st_mtime)
                self.try_all({"try:openat2-empty|/to-kit": (0, "")}, **given)
                self.assertEqual("", (kit / "Versions/A/Kit").read_text())
                self.assertEqual((marker, before), ((kit / "Kit").read_bytes(), (kit / "Kit").stat().st_mtime_ns))
            finally:
                outer.unlink(missing_ok=True)

    EMPTYING = ("empty", "fopen-w", "freopen-w", "openat2-empty", "truncate", "spawn-empty")

    def test_a_link_on_a_card_is_followed_through_the_descriptor_of_its_folder(self):
        with self.card() as (card, given):
            self.static_program()
            kit = card / "game/Kit.framework"
            self.run_probe(*self.KIT_LINKS, **given)
            marker = (kit / "Kit").read_bytes()
            self.try_all({f"try:fd-read|{self.KIT}|Kit": (0, "code"), f"try:fd-fopen-r|{self.KIT}|Kit": (0, "code"),
                          f"try:fd-openat2|{self.KIT}|Kit": (0, "code"),
                          f"try:fd-read-nofollow|{self.KIT}|Kit": (errno.ELOOP, ""),
                          f"try:path-itself|{self.KIT}/Kit": (errno.ELOOP, "")}, **given)
            for op in self.EMPTYING:
                with self.subTest(op):
                    (kit / "Versions/A/Kit").write_text("code")
                    self.try_all({f"try:fd-{op}|{self.KIT}|Kit": (0, "")}, **given)
                    self.assertEqual((marker, ""), ((kit / "Kit").read_bytes(), (kit / "Versions/A/Kit").read_text()))

    def test_a_link_elsewhere_to_a_card_s_own_place_is_followed_by_a_relative_name(self):
        with self.card() as (card, given):
            self.static_program()
            kit = card / "game/Kit.framework"
            outer = self.root / "to-kit"
            outer.symlink_to(kit / "Kit")
            try:
                self.run_probe(*self.KIT_LINKS, **given)
                marker = (kit / "Kit").read_bytes()
                before = (kit / "Kit").stat().st_mtime_ns
                self.try_all({"try:from|/|to-kit": (0, "code"), "try:fd-read|/|to-kit": (0, "code")}, **given)
                near = self.run_probe("in:/", "try:read|to-kit", "try:utimensat|to-kit", "try:openat2-nolinks|to-kit", **given)
                self.assertEqual([["0", "code"], ["0", ""], [str(errno.ELOOP), ""]],
                                 [near[f"try:{op}|to-kit"] for op in ("read", "utimensat", "openat2-nolinks")])
                self.assertEqual(1000, (kit / "Versions/A/Kit").stat().st_mtime)
                for op in self.EMPTYING:
                    with self.subTest(op):
                        (kit / "Versions/A/Kit").write_text("code")
                        self.assertEqual(["0", ""], self.run_probe("in:/", f"try:{op}|to-kit", **given)[f"try:{op}|to-kit"])
                        self.assertEqual("", (kit / "Versions/A/Kit").read_text())
                self.assertEqual((marker, before), ((kit / "Kit").read_bytes(), (kit / "Kit").stat().st_mtime_ns))
            finally:
                outer.unlink(missing_ok=True)

    def test_a_link_elsewhere_to_a_card_s_own_place_shows_the_file_by_a_relative_name(self):
        with self.card() as (card, given):
            kit = card / "game/Kit.framework"
            outer = self.root / "to-kit"
            outer.symlink_to(kit / "Kit")
            try:
                self.run_probe(*self.KIT_LINKS, **given)
                near = [f"try:size-{op}|to-kit" for op in ("stat", "fstatat", "statx", "faccessat", "lstat")]
                far = [f"try:size-{op}|/|to-kit" for op in ("fstatat", "statx", "faccessat")]
                out = self.run_probe("in:/", *near, *far, **given)
                self.assertEqual([["4", "0"]] * 3 + [["0", "0"]], [out[k] for k in near[:4]])
                self.assertEqual(out["try:size-lstat|to-kit"][1], "0")
                self.assertGreater(int(out["try:size-lstat|to-kit"][0]), 0)
                self.assertEqual([["4", "0"]] * 2 + [["0", "0"]], [out[k] for k in far])
                (kit / "Versions/A/Kit").unlink()
                out = self.run_probe("in:/", *near[:4], *far, **given)
                self.assertEqual([["-1", str(errno.ENOENT)]] * 7, [out[k] for k in near[:4] + far])
            finally:
                outer.unlink(missing_ok=True)

    def test_a_link_on_a_card_is_a_link_through_the_descriptor_of_its_folder(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            length = str(len("Versions/Current/Kit"))
            self.assertEqual({f"try:fd-size-{op}|{self.KIT}|Kit": [size, "0"] for op, size in
                              (("readlink", length), ("lstat", length), ("stat", "4"))},
                             self.run_probe(*(f"try:fd-size-{op}|{self.KIT}|Kit" for op in ("readlink", "lstat", "stat")), **given))

    def test_a_link_on_a_card_is_reported_as_an_error_and_not_as_its_record_without_a_free_descriptor(self):
        with self.card() as (card, given):
            outer = self.root / "to-kit"
            outer.symlink_to(f"{card}/game/Kit.framework/Kit")
            try:
                self.run_probe(*self.KIT_LINKS, **given)
                for name in (f"{self.KIT}/Kit", "/to-kit"):
                    self.try_all({f"try:{op}-full|{name}": (errno.EMFILE, "") for op in ("stat", "fstatat", "statx")}, **given)
                near = self.run_probe("in:/", *(f"try:{op}-full|to-kit" for op in ("stat", "fstatat", "statx")), **given)
                self.assertEqual({(str(errno.EMFILE), "")}, {tuple(v) for k, v in near.items() if k.startswith("try:")})
                plain = f"{self.KIT}/Versions/A/Kit"
                self.try_all({f"try:{op}-full|{plain}": (0, "") for op in ("stat", "fstatat", "statx")}, **given)
            finally:
                outer.unlink(missing_ok=True)

    def test_a_library_named_through_a_link_on_a_card_is_loaded(self):
        with self.card() as (card, given):
            source = self.root / "part.c"
            source.write_text("int part(void) { return 1; }\n")
            subprocess.run([self.cc, "-shared", "-fPIC", "-o", str(card / "game/part.so"), str(source)], check=True)
            self.run_probe("link:part.so|/mnt/card/game/again.so", **given)
            for op in ("dlopen", "dlmopen"):
                self.try_all({f"try:{op}|/mnt/card/game/{name}.so": (0, "") for name in ("part", "again")}, **given)

    def test_links_work_in_a_card_folder_whose_name_holds_a_space(self):
        with self.card() as (card, given):
            for source, volume in ((card / "My Games", card), (card / "My Card/Games", card / "My Card")):
                source.mkdir(parents=True)
                (source / "file").write_text("text")
                given["binds"] = f"{source}:/mnt/card"
                given["mounts"] = [("/", "ext4", "/dev/root"), (str(volume).replace(" ", "\\040"), "exfat", "/dev/sdb1")]
                self.assertEqual(["1", "0"], self.run_probe("link:file|/mnt/card/again", **given)["link:file|/mnt/card/again"])
                self.assertFalse((source / "again").is_symlink())
                self.assertEqual(["1", "text"], self.run_probe("/mnt/card/again", **given)["/mnt/card/again"])

    def test_an_open_that_refuses_magic_links_refuses_a_descriptor_path_but_not_a_link(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            for name in ("Kit", "Versions/Current/Kit"):
                self.try_all({f"try:fd-openat2-nomagic|{self.KIT}|{name}": (errno.ELOOP, ""),
                              f"try:fd-openat2|{self.KIT}|{name}": (0, "code")}, **given)
                plain = f"try:openat2-nomagic|{self.KIT}/{name}"
                self.assertIn(self.run_probe(plain, **given)[plain], (["0", "code"], [str(errno.ENOSYS), ""]))

    def test_a_link_that_cannot_be_made_leaves_the_card_unmarked(self):
        with self.card() as (card, given):
            (card / "file").write_text("file")
            (card / "taken").write_text("taken")
            self.run_probe("link:file|/mnt/card/taken", **given)
            self.assertFalse((card / ".droiddeck-links").exists())
            self.assertEqual("taken", (card / "taken").read_text())

    def test_a_link_on_a_card_that_cannot_be_read_keeps_its_mode(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            link = card / "game/Kit.framework/Kit"
            link.chmod(0o640)
            self.try_all({f"try:fchmodat-full|{self.KIT}/Kit": (errno.EMFILE, "")}, f"show:{self.KIT}/Kit", **given)
            self.assertEqual(0o640, link.stat().st_mode & 0o777)

    def test_a_chain_of_links_elsewhere_that_leads_to_a_link_on_a_card_is_followed_to_the_file(self):
        with self.card() as (card, given):
            kit = card / "game/Kit.framework"
            chain = {"to-kit": f"{self.KIT}/Kit", "next-kit": "to-kit", "own-kit": f"{self.root}/to-kit"}
            for name, target in chain.items():
                (self.root / name).symlink_to(target)
            try:
                self.run_probe(*self.KIT_LINKS, **given)
                marker = (kit / "Kit").read_bytes()
                for name in ("next-kit", "own-kit"):
                    (kit / "Versions/A/Kit").write_text("code")
                    self.try_all({f"try:openat2|/{name}": (0, "code"), f"try:openat2-nofollow|/{name}": (40, "")}, **given)
                    self.try_all({f"try:openat2-empty|/{name}": (0, "")}, **given)
                    self.assertEqual("", (kit / "Versions/A/Kit").read_text())
                    self.assertEqual(marker, (kit / "Kit").read_bytes())
            finally:
                for name in chain:
                    (self.root / name).unlink(missing_ok=True)

    def test_a_link_on_a_card_is_followed_through_a_folder_link_elsewhere(self):
        with self.card() as (card, given):
            kit = card / "game/Kit.framework"
            links = {"to-game": str(card / "game"), "to-kit-dir": "to-game/Kit.framework", "to-current": str(kit / "Versions/Current")}
            for name, target in links.items():
                (self.root / name).symlink_to(target)
            try:
                self.run_probe(*self.KIT_LINKS, **given)
                marker = (kit / "Kit").read_bytes()
                for path in ("to-game/Kit.framework/Kit", "to-game/Kit.framework/Versions/Current/Kit",
                             "to-kit-dir/Kit", "to-kit-dir/Versions/Current/Kit", "to-current/Kit"):
                    self.try_all({f"try:openat2|/{path}": (0, "code"), f"try:from|/|{path}": (0, "code")}, **given)
                self.assertEqual("Versions/Current/Kit", self.run_probe("show:/to-game/Kit.framework/Kit", **given)
                                 ["show:/to-game/Kit.framework/Kit"][1])
                self.try_all({"try:openat2-empty|/to-kit-dir/Kit": (0, "")}, **given)
                self.assertEqual((marker, ""), ((kit / "Kit").read_bytes(), (kit / "Versions/A/Kit").read_text()))
            finally:
                for name in links:
                    (self.root / name).unlink(missing_ok=True)

    def test_a_link_on_a_card_is_followed_from_a_folder_above_the_mounted_one(self):
        with self.card() as (card, given):
            given["binds"] = f"{card}:{card}|{card / 'game'}:/mnt/card"
            links = [link.replace("/mnt/card/game/", "/mnt/card/") for link in self.KIT_LINKS]
            self.run_probe(*links, **given)
            kit = card / "game/Kit.framework"
            marker = (kit / "Kit").read_bytes()
            self.try_all({f"try:from|{card}|game/Kit.framework/Kit": (0, "code")}, **given)
            self.try_all({f"try:from-empty|{card}|game/Kit.framework/Kit": (0, "")}, **given)
            self.assertEqual((marker, ""), ((kit / "Kit").read_bytes(), (kit / "Versions/A/Kit").read_text()))

    def test_a_link_on_a_card_that_cannot_be_read_is_not_emptied(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            link = card / "game/Kit.framework/Kit"
            marker = link.read_bytes()
            link.chmod(0o200)
            if os.access(link, os.R_OK):
                self.skipTest("this user reads every file")
            self.try_all({f"try:openat2-empty|{self.KIT}/Kit": (errno.EACCES, "")}, **given)
            link.chmod(0o600)
            self.assertEqual(marker, link.read_bytes())

    def test_a_hard_link_to_a_card_link_stays_a_link_in_another_mount(self):
        with self.card() as (card, given):
            first, second = card / "first", card / "second"
            first.mkdir()
            second.mkdir()
            (first / "file").write_text("first")
            (second / "file").write_text("second")
            given["binds"] = f"{first}:/mnt/first|{second}:/mnt/second"
            given["mounts"] = [("/", "ext4", "/dev/root"), (str(card), "exfat", "/dev/sdb1")]
            self.try_all({"try:link-nofollow|/mnt/first/alias|/mnt/second/copy": (0, "")}, "link:file|/mnt/first/alias", **given)
            result = self.run_probe("/mnt/second/copy", "show:/mnt/second/copy", **given)
            self.assertEqual(["1", "second"], result["/mnt/second/copy"])
            self.assertEqual("file", result["show:/mnt/second/copy"][1])

    def test_a_card_link_copied_as_a_hard_link_marks_the_folder_it_reaches(self):
        with self.card() as (card, given):
            first, second = card / "first", card / "second"
            first.mkdir()
            second.mkdir()
            (first / "file").write_text("first")
            (second / "file").write_text("second")
            given["mounts"] = [("/", "ext4", "/dev/root"), (str(first), "exfat", "/dev/sdb1"), (str(second), "exfat", "/dev/sdb1")]
            given["binds"] = f"{first}:/mnt/first|{second}:/mnt/second"
            self.try_all({"try:link-nofollow|/mnt/first/alias|/mnt/second/copy": (0, "")}, "link:file|/mnt/first/alias", **given)
            result = self.run_probe("/mnt/second/copy", **given)
            self.assertEqual(["1", "second"], result["/mnt/second/copy"])

    def test_realpath_goes_through_a_system_link_that_leads_to_a_card_link(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            made = {"by-name": f"{self.KIT}/Kit", "by-storage": str(card / "game/Kit.framework/Kit"), "plain": str(card / "game/Kit.framework/Versions/A/Kit")}
            try:
                for name, target in made.items():
                    (self.root / name).symlink_to(target)
                want = self.run_probe(f"real:{self.KIT}/Versions/A/Kit", **given)[f"real:{self.KIT}/Versions/A/Kit"]
                result = self.run_probe(*(f"real:/{name}" for name in made), **given)
                self.assertEqual({f"real:/{name}": want for name in made}, {f"real:/{name}": result[f"real:/{name}"] for name in made})
            finally:
                for name in made:
                    (self.root / name).unlink(missing_ok=True)

    def test_a_new_program_writes_through_a_card_link_made_after_its_output_was_chosen(self):
        with self.card() as (card, given):
            self.static_program()
            self.run_probe(*self.KIT_LINKS, **given)
            late = f"{self.KIT}/Late"
            result = self.run_probe(f"try:spawn-empty-late|{late}|Versions/A/Kit", late, f"show:{late}", **given)
            self.assertEqual("0", result[f"try:spawn-empty-late|{late}|Versions/A/Kit"][0])
            self.assertEqual("Versions/A/Kit", result[f"show:{late}"][1])
            self.assertEqual("", (card / "game/Kit.framework/Versions/A/Kit").read_text())

    def test_a_new_program_writes_to_the_file_that_replaced_a_card_link(self):
        with self.card() as (card, given):
            kit = card / "game/Kit.framework"
            self.static_program()
            self.run_probe(*self.KIT_LINKS, "link:nowhere|/mnt/card/output", **given)
            (card / "plain").write_text("old")
            self.try_all({"try:spawn-swap|/mnt/card/output|/mnt/card/plain": (0, "")}, **given)
            self.assertEqual("", (card / "output").read_text())
            for name in ("/mnt/card/chosen", "/to-chosen"):
                (self.root / "to-chosen").unlink(missing_ok=True)
                (self.root / "to-chosen").symlink_to("/mnt/card/chosen")
                self.addCleanup((self.root / "to-chosen").unlink, missing_ok=True)
                (card / "old").write_text("old")
                (card / "plain").write_text("new")
                (card / "chosen").unlink(missing_ok=True)
                case = f"try:spawn-swap-through|{name}|/mnt/card/plain"
                self.try_all({case: (0, "")}, "link:old|/mnt/card/chosen", **given)
                self.assertEqual("old", (card / "old").read_text())
                self.assertFalse((card / "plain").exists())
            marker = (kit / "Kit").read_bytes()
            for op in ("spawn-from", "spawn-from-scheduled"):
                (kit / "Versions/A/Kit").write_text("code")
                self.try_all({f"try:{op}|{self.KIT}|Kit": (0, "")}, **given)
                self.assertEqual(marker, (kit / "Kit").read_bytes())
                self.assertEqual("", (kit / "Versions/A/Kit").read_text())

    def test_a_new_program_opens_through_the_folder_link_that_is_there_when_it_starts(self):
        for op in ("spawn-turn", "spawn-turn-nofollow", "spawn-turn-from"):
            with self.subTest(op), self.card() as (card, given):
                self.static_program()
                for name in ("old", "new"):
                    (card / name).mkdir()
                    (card / name / "file").write_text(name)
                self.try_all({f"try:{op}|/mnt/card/dir|new": (0, "")}, "link:old|/mnt/card/dir", **given)
                self.assertEqual(("old", ""), ((card / "old/file").read_text(), (card / "new/file").read_text()))

    def test_a_new_program_follows_links_from_where_its_earlier_file_actions_lead(self):
        with self.card() as (card, given):
            self.static_program()
            (card / "base/real").mkdir(parents=True)
            (card / "base/file").write_text("old")
            links = ("link:real|/mnt/card/base/dir", "link:file|/mnt/card/base/chosen")
            self.run_probe(*links, **given)
            marker = (card / "base/chosen").read_bytes()
            self.try_all({"try:spawn-own|/mnt/card/base|/proc/self/fd/63/chosen": (errno.ENOENT, "")}, **given)
            self.assertEqual((marker, "old"), ((card / "base/chosen").read_bytes(), (card / "base/file").read_text()))
            self.try_all({"try:spawn-down|/mnt/card/base|dir": (0, ""),
                          "try:spawn-alias|/mnt/card/base|/proc/self/fd/63/chosen": (0, "")}, "try:stat|/mnt/card/base/chosen", **given)
            self.assertEqual((marker, ""), ((card / "base/chosen").read_bytes(), (card / "base/file").read_text()))

    def test_links_on_a_card_that_lead_back_through_the_current_folder_end(self):
        with self.card() as (_, given):
            for path in ("loop/more", "/proc/self/cwd/loop/more", "/proc/self/cwd/loop"):
                with self.subTest(path):
                    case = f"try:read|{path}"
                    result = self.run_probe("link:/proc/self/cwd/loop|/mnt/card/loop", "in:/mnt/card", case, **given)
                    self.assertEqual([str(errno.ELOOP), ""], result[case])

    def test_a_link_on_a_card_that_cannot_be_read_is_not_truncated_or_emptied_by_a_new_program(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            link = card / "game/Kit.framework/Kit"
            marker = link.read_bytes()
            outer = self.root / "to-kit"
            outer.symlink_to(f"{self.KIT}/Kit")
            try:
                self.try_all({f"try:truncate-full|{self.KIT}/Kit": (errno.EMFILE, ""),
                              "try:truncate-full|/to-kit": (errno.EMFILE, "")}, **given)
                mode = link.stat().st_mode
                self.try_all({"try:fchmodat-full|/to-kit": (errno.EMFILE, "")}, "try:stat|/to-kit", **given)
                self.assertEqual((marker, mode), (link.read_bytes(), link.stat().st_mode))
                link.chmod(0o200)
                if os.access(link, os.R_OK):
                    self.skipTest("this user reads every file")
                self.try_all({f"try:{op}|{self.KIT}/Kit": (errno.EACCES, "") for op in ("truncate", "spawn-empty", "fopen-w", "freopen-w", "fopen-a")}, **given)
                near = self.run_probe(f"in:{self.KIT}", "try:fopen-w|Kit", "try:freopen-w|Kit", **given)
                self.assertEqual([[str(errno.EACCES), ""]] * 2, [near[f"try:{op}|Kit"] for op in ("fopen-w", "freopen-w")])
                link.chmod(0o600)
                self.assertEqual(marker, link.read_bytes())
                self.try_all({f"try:truncate|{self.KIT}/Kit": (0, "")}, **given)
                self.assertEqual((marker, ""), (link.read_bytes(), (card / "game/Kit.framework/Versions/A/Kit").read_text()))
            finally:
                outer.unlink(missing_ok=True)

    def test_a_file_the_size_of_a_card_link_can_still_be_truncated(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            for plain in (card / "game/plain", self.root / "plain"):
                plain.write_bytes(b"x" * 4111)
            (self.root / "plain").chmod(0o200)
            try:
                self.try_all({"try:truncate-full|/plain": (0, "")}, **given)
                (self.root / "plain").chmod(0o600)
                (self.root / "plain").write_bytes(b"x" * 4111)
                (self.root / "plain").chmod(0o200)
                self.try_all({"try:truncate|/mnt/card/game/plain": (0, ""), "try:truncate|/plain": (0, "")}, **given)
                self.assertEqual([0, 0], [p.stat().st_size for p in (card / "game/plain", self.root / "plain")])
            finally:
                (self.root / "plain").unlink(missing_ok=True)

    def test_a_link_elsewhere_that_leads_to_a_link_on_a_card_moves_nothing_when_named_with_a_slash(self):
        for inside in (False, True):
            with self.subTest(inside=inside), self.card() as (card, given):
                outer = self.root / "to-resources"
                outer.symlink_to(f"{self.KIT}/Resources" if inside else str(card / "game/Kit.framework/Resources"))
                try:
                    self.run_probe(*self.KIT_LINKS, **given)
                    self.try_all({"try:rename|/to-resources/|/mnt/card/taken": (20, ""),
                                  "try:renameat|/to-resources/|/mnt/card/taken": (20, ""),
                                  "try:exchange|/to-resources/|/mnt/card/game": (20, ""),
                                  "try:rmdir|/to-resources/": (20, ""), "try:rmdirat|/to-resources/": (20, "")}, **given)
                    self.assertTrue(outer.is_symlink())
                    self.assertFalse((card / "taken").exists())
                    self.assertTrue((card / "game/Kit.framework/Versions/A/Resources/info.txt").exists())
                    if not inside:
                        self.try_all({"try:read|/to-resources/info.txt": (0, "info")}, **given)
                finally:
                    outer.unlink(missing_ok=True)

    def test_openat2_that_allows_no_links_counts_a_folder_link_elsewhere(self):
        with self.card() as (card, given):
            outer = self.root / "to-kit-dir"
            outer.symlink_to(str(card / "game/Kit.framework"))
            (card / "game/Kit.framework/plain").write_bytes(b"x" * 4111)
            try:
                self.try_all({"try:openat2-nolinks|/to-kit-dir/plain": (40, ""), "try:openat2|/to-kit-dir/plain": (0, "xxxxxxx")},
                             *self.KIT_LINKS, **given)
            finally:
                outer.unlink(missing_ok=True)

    def test_a_link_is_announced_once_the_system_folder_can_be_written_again(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            mark = self.root / "var/lib/ddnatv/card-links"
            mark.unlink()
            mark.parent.chmod(0o500)
            try:
                if os.access(mark.parent, os.W_OK):
                    self.skipTest("needs a folder that refuses writes")
                self.run_probe("Kit", f"mode:0700|{mark.parent}", "link:Kit|/mnt/card/game/Kit.framework/more",
                               cwd=card / "game/Kit.framework", **given)
            finally:
                mark.parent.chmod(0o700)
            self.assertTrue(mark.is_symlink())

    def test_a_link_on_a_card_is_followed_from_an_unmounted_folder_above_it(self):
        with self.card() as (card, given):
            given["binds"] = f"{card / 'game'}:/mnt/card"
            links = [link.replace("/mnt/card/game/", "/mnt/card/") for link in self.KIT_LINKS]
            self.run_probe(*links, **given)
            self.try_all({f"try:from|/proc/self/root{card}|game/Kit.framework/Kit": (0, "code"),
                          f"try:from|/proc/self/root{card}|game/Kit.framework/Versions/Current/Kit": (0, "code")}, **given)

    def test_a_link_on_a_card_is_followed_when_a_path_open_also_asks_for_a_new_file(self):
        with self.card() as (_, given):
            self.try_all({f"try:path-excl|{self.KIT}/Kit": (0, "code")}, *self.KIT_LINKS, **given)

    def test_making_links_on_a_card_leaves_only_whole_links(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, *self.KIT_LINKS, **given)
            kit = card / "game/Kit.framework"
            self.assertEqual(["Kit", "Resources", "Versions"], sorted(p.name for p in kit.iterdir()))
            self.assertEqual({4111}, {(kit / name).stat().st_size for name in ("Kit", "Resources")})
            self.assertEqual([], [p for p in card.rglob(".droiddeck-link-*")])

    def test_a_card_that_refuses_a_guarded_rename_still_gets_whole_links_and_keeps_its_files(self):
        tmp, whole = Path(self.tmp.name), self.hook
        (tmp / "refuse.h").write_text("#include <sys/syscall.h>\n#undef SYS_renameat2\n#define SYS_renameat2 9999\n")
        (tmp / "refusing-gcc").write_text(f'#!/bin/sh\nexec {self.cc} -include {shlex.quote(str(tmp / "refuse.h"))} "$@"\n')
        (tmp / "refusing-gcc").chmod(0o755)
        (tmp / "refusing-strip").symlink_to(shutil.which(self.cc[:-3] + "strip"))
        self.addCleanup(setattr, self, "hook", whole)
        self.hook = tmp / "refusing.so"
        subprocess.run(["bash", str(HOOK_BUILD), str(self.hook), str(tmp / "refusing-gcc")], check=True, capture_output=True)
        with self.card() as (card, given):
            (card / "taken").write_text("mine")
            made, log = self.run_probe("link:real|/mnt/card/made", "link:real|/mnt/card/taken", syscalls=True, **given)
            self.assertEqual(["1", "0"], made["link:real|/mnt/card/made"])
            self.assertEqual("17", made["link:real|/mnt/card/taken"][1])
            self.assertRegex(log, r'renameat\([^)]*\.droiddeck-link-[^)]*/made"\) = 0')
            self.assertEqual("mine", (card / "taken").read_text())
            self.assertEqual(4111, (card / "made").stat().st_size)
            self.assertEqual([], list(card.glob(".droiddeck-link-*")))

    def test_a_file_that_only_has_the_size_of_a_card_link_stays_a_file(self):
        with self.card() as (card, given):
            self.run_probe(*self.KIT_LINKS, **given)
            (card / "game/plain").write_bytes(b"x" * 4111)
            result = self.run_probe("show:/mnt/card/game/plain", "/mnt/card/game/plain/more", **given)
            self.assertEqual(["000", "", "-1", "-1", "0"], result["show:/mnt/card/game/plain"])
            self.assertEqual(["0", "-"], result["/mnt/card/game/plain/more"])

    def test_links_elsewhere_stay_links_of_the_filesystem(self):
        with self.card() as (_, given):
            result = self.run_probe("link:made-target|/made-link", "link:real|/mnt/links/made", "show:/made-link",
                                    binds=given["binds"] + f"|{self.links}:/mnt/links", mounts=given["mounts"])
            try:
                self.assertEqual(["1", "0"], result["link:made-target|/made-link"])
                self.assertEqual(["1", "0"], result["link:real|/mnt/links/made"])
                self.assertEqual("made-target", os.readlink(self.root / "made-link"))
                self.assertEqual("real", os.readlink(self.links / "made"))
                self.assertFalse(os.path.lexists(self.root / "var/lib/ddnatv/card-links"))
            finally:
                (self.root / "made-link").unlink(missing_ok=True)
                (self.links / "made").unlink(missing_ok=True)

    def test_a_card_without_links_costs_one_more_lookup_per_program(self):
        with self.card() as (card, given):
            _, log = self.run_probe(*[f"{self.KIT}/Versions/A/Kit"] * 5, syscalls=True, **given)
            self.assertNotIn("SIGSEGV", log)
            read = re.findall(r'readlinkat\([^,"]*,\s*"([^"]*)"', log)
            self.assertTrue(read)
            self.assertEqual([], [path for path in read if path.startswith(str(card))])
            self.assertFalse((card / ".droiddeck-links").exists())

    def test_waiting_for_a_child_that_still_runs_looks_for_no_new_links(self):
        plain = f"{self.KIT}/Versions/A/Kit"
        for wait in ("w", "s"):
            with self.subTest(wait=wait), self.card() as (_, given):
                asked = f"poll:{wait}:{plain}"
                result, log = self.run_probe(plain, asked, syscalls=True, **given)
                self.assertEqual(["1"], result[asked])
                self.assertEqual(1, log.count("/var/lib/ddnatv/card-links"))

    def test_mounts_on_filesystems_without_links_skip_the_link_walk(self):
        real, parent, _ = self.links_volume()
        binds = f"{self.links}:/mnt/links"
        tables = [[("/", "ext4", "/dev/root"), (real, "exfat", "/dev/sdb1")],
                  [("/", "ext4", "/dev/root"), (parent, "vfat", "/dev/sdb1")],
                  [("/", "ext4", "/dev/root"), (real, "vfat", "/dev/sdb1"), (f"{real}/real", "exfat", "/dev/sdc1")]]
        for table in tables:
            result = self.run_probe("/mnt/links/guest", "/mnt/links/real/up/sub/file.txt",
                                    "/mnt/links/real/sub/file.txt", "/mnt/links/real/missing",
                                    "lstat:/mnt/links/real/sub", binds=binds, mounts=table)
            self.assertNotEqual(result["/mnt/links/guest"], ["1", "rootfs"], table)
            self.assertEqual(result["/mnt/links/real/up/sub/file.txt"], ["0", "-"], table)
            self.assertEqual(result["/mnt/links/real/sub/file.txt"], ["1", "deep"], table)
            self.assertEqual(result["/mnt/links/real/missing"], ["0", "-"], table)
            self.assertEqual(result["lstat:/mnt/links/real/sub"], ["1", "0"], table)

    def test_a_mount_table_without_the_mount_keeps_the_link_walk(self):
        binds = f"{self.links}:/mnt/links"
        paths = {"/mnt/links/guest": ["1", "rootfs"], "/mnt/links/real/up/sub/file.txt": ["1", "deep"]}
        result = self.run_probe(*paths, binds=binds, mounts=[])
        for path, want in paths.items():
            self.assertEqual(result[path], want, path)

    def test_drive_links_into_mounts_without_links_skip_the_last_link_check(self):
        real, parent, name = self.links_volume()
        binds = f"{self.links}:/mnt/links"
        tables = [[("/", "ext4", "/dev/root"), (real, "exfat", "/dev/sdb1")],
                  [("/", "ext4", "/dev/root"), (f"/mnt/media_rw/{name}", "exfat", "/dev/sdb1"), (real, "fuse", "/dev/fuse")]]
        for table in tables:
            result, log = self.run_probe("/pfx/card/dosdevices/d:/real/sub/file.txt", "/pfx/card/dosdevices/d:/real/missing",
                                         "lstat:/pfx/card/dosdevices/d:/real/sub", binds=binds, mounts=table, syscalls=True)
            self.assertEqual(result["/pfx/card/dosdevices/d:/real/sub/file.txt"], ["1", "deep"], table)
            self.assertEqual(result["/pfx/card/dosdevices/d:/real/missing"], ["0", "-"], table)
            self.assertEqual(result["lstat:/pfx/card/dosdevices/d:/real/sub"], ["1", "0"], table)
            for host in (f"{self.links}/real/sub/file.txt", f"{self.links}/real/missing"):
                self.assertEqual(self.readlinks_of(log, host), [], (host, table))

    def test_drive_links_into_mounts_with_links_still_check_the_last_link(self):
        real, _, _ = self.links_volume()
        binds = f"{self.links}:/mnt/links"
        paths = {"/pfx/card/dosdevices/d:/guest": ["1", "rootfs"], "/pfx/card/dosdevices/d:/file": ["1", "deep"],
                 "/pfx/card/dosdevices/d:/real/sub/file.txt": ["1", "deep"],
                 "/pfx/native/dosdevices/z:/etc/hostname": ["1", "rootfs"]}
        for table in (None, [("/", "ext4", "/dev/root"), (real, "ext4", "/dev/sda2")]):
            result, log = self.run_probe(*paths, binds=binds, mounts=table, syscalls=True)
            for path, want in paths.items():
                self.assertEqual(result[path], want, (path, table))
            self.assertNotEqual(self.readlinks_of(log, f"{self.links}/guest"), [], table)
            self.assertNotEqual(self.readlinks_of(log, f"{self.root}/etc/hostname"), [], table)

    def test_relative_lookups_beside_a_nested_mount_keep_their_directory(self):
        real, _, name = self.links_volume()
        base = "/mnt/links/real"
        binds = f"{self.links}:/mnt/links|{self.library}:{base}/runtime"
        sibling = f"parent:{base}|sub/file.txt|{base}/sub/file.txt"
        nested = f"parent:{base}|runtime/Some Game/game.txt|{base}/runtime/Some Game/game.txt"
        missing = f"parent:{base}|sub/no-such-file|{base}/sub/file.txt"
        tables = [([(real, "exfat", "/dev/sdb1")], True),
                  ([(real, "ext4", "/dev/sdb1")], False),
                  ([(real, "fuse", "/dev/fuse")], False),
                  ([(f"/mnt/media_rw/{name}", "exfat", "/dev/sdb1"), (real, "fuse", "/dev/fuse")], False)]
        for mounts, relative in tables:
            table = [("/", "ext4", "/dev/root"), *mounts]
            result, log = self.run_probe(sibling, nested, missing, binds=binds, mounts=table, syscalls=True)
            self.assertEqual(result, {sibling: ["1"], nested: ["1"], missing: ["0"]})
            stats = re.findall(r'(?:fstatat|statx)\([^,"]*,\s*"([^"]*)"', log)
            for path in ("sub/file.txt", "sub/no-such-file"):
                self.assertEqual(path in stats, relative, table)
            self.assertNotIn("runtime/Some Game/game.txt", stats)

    def test_sibling_lookup_keeps_policy_paths_and_rechecks_a_moved_directory(self):
        card = Path(self.tmp.name) / "policy-card"
        (card / "bin").mkdir(parents=True)
        (card / "new").mkdir()
        (card / "bin/tool").write_text("tool")
        (card / "bin/discard").touch()
        (card / "new/replacement").touch()
        binds = f"{card}:/mnt/card|{self.library}:/mnt/card/bin/runtime"
        table = [("/", "ext4", "/dev/root"), (str(card.resolve()), "exfat", "/dev/sdb1")]
        result, log = self.run_probe("sibling-policy", binds=binds, mounts=table, syscalls=True)
        self.assertEqual(result["sibling-policy"], ["1", "1", "1", "1"])
        self.assertIn(f'"{card.resolve()}/bin/discard"', log)

    def test_relative_parent_walks_inside_mounts_without_links_stay_relative(self):
        real, _, _ = self.links_volume()
        binds = f"{self.links}:/mnt/links"
        paths = {"sub/deeper/../file.txt": ["1", "deep"], "sub/deeper/more/../more/leaf.txt": ["1", "leaf"],
                 "../real/sub/file.txt": ["1", "deep"], "../../../etc/hostname": ["1", "rootfs"],
                 "sub/../../../../etc/hostname": ["1", "rootfs"]}
        for kind, relative in (("exfat", True), ("ext4", False)):
            table = [("/", "ext4", "/dev/root"), (real, kind, "/dev/sdb1")]
            result, log = self.run_probe("cd:/mnt/links/real", *paths, binds=binds, mounts=table, syscalls=True)
            for path, want in paths.items():
                self.assertEqual(result[path], want, (path, kind))
            stats = [m.group(1) for m in re.finditer(r'(?:fstatat|statx)\([^,"]*,\s*"([^"]*)"', log)]
            for path in ("sub/deeper/../file.txt", "sub/deeper/more/../more/leaf.txt", "../real/sub/file.txt"):
                self.assertEqual(path in stats, relative, (path, kind, stats))
            for path in ("../../../etc/hostname", "sub/../../../../etc/hostname"):
                self.assertNotIn(path, stats, (path, kind))
        nested = f"{binds}|{self.library}:/mnt/links/real/sub"
        table = [("/", "ext4", "/dev/root"), (real, "exfat", "/dev/sdb1")]
        result, log = self.run_probe("cd:/mnt/links/real", "sub/deeper/../game.txt", binds=nested, mounts=table,
                                     syscalls=True)
        stats = [m.group(1) for m in re.finditer(r'(?:fstatat|statx)\([^,"]*,\s*"([^"]*)"', log)]
        self.assertNotIn("sub/deeper/../game.txt", stats)
        walk = "sub/Some Game/../Some Game/game.txt"
        for order in ((f"{self.links}:/mnt/links", f"{self.links}:/mnt/longer/alias"),
                      (f"{self.links}:/mnt/longer/alias", f"{self.links}:/mnt/links")):
            shared = "|".join(order) + f"|{self.library}:/mnt/links/real/sub"
            results = [self.run_probe("cd:/mnt/links/real", walk, binds=shared,
                                      mounts=[("/", "ext4", "/dev/root"), (real, kind, "/dev/sdb1")])[walk]
                       for kind in ("ext4", "exfat")]
            self.assertEqual(results[0], results[1], order)

    def test_relative_parent_walks_honour_identity_binds_shared_guest_paths_and_the_rootfs(self):
        real, _, _ = self.links_volume()
        tmp = os.path.realpath(self.tmp.name)
        card = f"{tmp}/identity-card"
        os.makedirs(f"{card}/real/sub/deeper", exist_ok=True)
        Path(f"{card}/real/sub/file.txt").write_text("identity")
        binds = f"{self.links}:{card}|{card}/real/sub:{card}/real/sub"
        walk = "sub/deeper/../file.txt"
        results = [self.run_probe(f"cd:{card}/real", walk, binds=binds,
                                  mounts=[("/", "ext4", "/dev/root"), (real, kind, "/dev/sdb1")])[walk]
                   for kind in ("ext4", "exfat")]
        self.assertEqual(results[0], results[1])
        twins = (f"{tmp}/twin-a", f"{tmp}/twin-b")
        for twin in twins:
            os.makedirs(f"{twin}/only/sub/deeper", exist_ok=True)
            Path(f"{twin}/only/sub/file.txt").write_text(os.path.basename(twin))
        for order in (twins, twins[::-1]):
            shared = "|".join(f"{src}:/mnt/twin" for src in order)
            result, log = self.run_probe("cd:/mnt/twin/only", walk, binds=shared, syscalls=True,
                                         mounts=[("/", "ext4", "/dev/root")] +
                                                [(twin, "exfat", f"/dev/sd{i}1") for i, twin in zip("bc", twins)])
            stats = [m.group(1) for m in re.finditer(r'(?:fstatat|statx)\([^,"]*,\s*"([^"]*)"', log)]
            self.assertEqual(result[walk], ["1", os.path.basename(order[0])], order)
            self.assertNotIn(walk, stats, order)
        climb = "../../etc/hostname"
        for kind in ("ext4", "exfat"):
            result = self.run_probe("cd:/etc", climb, binds=f"{tmp}:/mnt/card",
                                    mounts=[("/", "ext4", "/dev/root"), (tmp, kind, "/dev/sdb1")])
            self.assertEqual(result[climb], ["1", "rootfs"], kind)


if __name__ == "__main__":
    unittest.main()
