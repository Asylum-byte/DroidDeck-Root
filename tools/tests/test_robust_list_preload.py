from pathlib import Path
import os
import subprocess
import tempfile
import unittest

PRELOAD = Path(__file__).resolve().parents[1] / "linuxfs/preload"

PROGRAM = r"""
#define _GNU_SOURCE
#include <errno.h>
#include <linux/futex.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

static int ask(const char *name) {
  struct robust_list_head *head = NULL;
  size_t len = 0;
  errno = 0;
  long ret = syscall(SYS_get_robust_list, 0, &head, &len);
  int ok = ret == 0 && head != NULL && len == sizeof(*head) && head->futex_offset < 0;
  printf("%s %s ret=%ld errno=%d len=%zu\n", name, ok ? "ok" : "failed", ret, errno, len);
  return ok;
}

static int leader_gone(void) {
  char line[256];
  FILE *status = fopen("/proc/self/status", "r");
  int zombie = 0;
  while (status && fgets(line, sizeof line, status))
    if (!strncmp(line, "State:", 6)) zombie = strchr(line, 'Z') != NULL;
  if (status) fclose(status);
  return zombie;
}

static void *after_leader(void *unused) {
  (void)unused;
  for (int i = 0; i < 200 && !leader_gone(); i++) usleep(10000);
  printf("leader %s\n", leader_gone() ? "zombie" : "alive");
  exit(ask("after-leader-exit") ? 0 : 1);
}

static void *thread(void *unused) {
  (void)unused;
  return (void *)(long)ask("thread");
}

int main(void) {
  pthread_t t;
  void *ok;
  if (!ask("main")) return 1;
  pthread_create(&t, NULL, thread, NULL);
  pthread_join(t, &ok);
  if (!ok) return 1;
  pthread_create(&t, NULL, after_leader, NULL);
  pthread_exit(NULL);
}
"""


OWNERS = r"""
#define _GNU_SOURCE
#include <errno.h>
#include <linux/futex.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

static uint32_t *word;

static long wait_ms(uint32_t value, int ms, int *took) {
  struct timespec timeout = {ms / 1000, ms % 1000 * 1000000L}, from, to;
  clock_gettime(CLOCK_MONOTONIC, &from);
  long r = syscall(SYS_futex, word, FUTEX_WAIT, value, ms ? &timeout : NULL, NULL, 0);
  int kept = errno;
  clock_gettime(CLOCK_MONOTONIC, &to);
  *took = (int)((to.tv_sec - from.tv_sec) * 1000 + (to.tv_nsec - from.tv_nsec) / 1000000);
  return r ? -kept : 0;
}

static pid_t owner(int wake_after_ms) {
  pid_t pid = fork();
  if (pid < 0) _exit(1);
  if (pid) return pid;
  if (wake_after_ms) {
    usleep(wake_after_ms * 1000);
    *word = 0;
    syscall(SYS_futex, word, FUTEX_WAKE, 1, NULL, NULL, 0);
  }
  pause();
  _exit(0);
}

static long wait_long(uint32_t value) {
  struct timespec timeout = {sizeof(long) == 8 ? INT64_MAX : INT32_MAX, 0};
  return syscall(SYS_futex, word, FUTEX_WAIT, value, &timeout, NULL, 0) ? -errno : 0;
}

static void end(pid_t pid) {
  kill(pid, SIGKILL);
  waitpid(pid, NULL, 0);
}

int main(void) {
  int took;
  word = mmap(NULL, 4096, PROT_READ | PROT_WRITE, MAP_SHARED | MAP_ANONYMOUS, -1, 0);
  pid_t pid = owner(0);
  uint32_t held = *word = (uint32_t)pid | FUTEX_WAITERS;
  long r = wait_ms(held, 1300, &took);
  printf("alive %ld %d %d\n", r, *word == held, took >= 1290 && took < 1900);
  struct timespec bad = {0, 1000000000}, below = {-1, 0};
  r = syscall(SYS_futex, word, FUTEX_WAIT, held, &bad, NULL, 0) ? -errno : 0;
  printf("invalid %ld", r);
  r = syscall(SYS_futex, word, FUTEX_WAIT, held, &below, NULL, 0) ? -errno : 0;
  printf(" %ld\n", r);
  end(pid);
  r = wait_ms(held, 20000, &took);
  printf("killed %ld %08x %d\n", r, *word, took < 1000);
  *word = held;
  r = wait_ms(held, 0, &took);
  printf("forever %ld %08x %d\n", r, *word, took < 1000);
  r = wait_ms(held, 1000, &took);
  printf("changed %ld\n", r);
  pid = owner(700);
  held = *word = (uint32_t)pid | FUTEX_WAITERS;
  r = wait_ms(held, 20000, &took);
  printf("woken %ld %08x %d\n", r, *word, took >= 600 && took < 2000);
  end(pid);
  pid = owner(700);
  held = *word = (uint32_t)pid | FUTEX_WAITERS;
  r = wait_long(held);
  printf("long %ld %08x\n", r, *word);
  end(pid);
  *word = (uint32_t)pid;
  r = wait_ms((uint32_t)pid, 700, &took);
  printf("no lock %ld %d\n", r, *word == (uint32_t)pid);
  return 0;
}
"""


class RobustListAfterLeaderExit(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp())
        cls.lib = cls.tmp / "librobust.so"
        subprocess.run(["cc", "-O2", "-Wall", "-Werror", "-fPIC", "-shared", "-pthread", "-o", str(cls.lib),
                        str(PRELOAD / "robust.c"), str(PRELOAD / "fsync.c"), str(PRELOAD / "noexec.c"),
                        str(PRELOAD / "writewatch.c"), str(PRELOAD / "clockpause.c"), "-ldl"], check=True)
        source = cls.tmp / "robust.c"
        source.write_text(PROGRAM)
        subprocess.run(["cc", "-O2", "-Wall", "-Werror", "-pthread", "-o", str(cls.tmp / "robust"), str(source)],
                       check=True)

    def test_every_thread_gets_its_list_after_the_first_thread_exits(self):
        result = subprocess.run([str(self.tmp / "robust")], capture_output=True, text=True, timeout=30,
                                env=dict(os.environ, LD_PRELOAD=str(self.lib)))
        self.assertIn("leader zombie", result.stdout)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertIn("after-leader-exit ok", result.stdout)

    def test_a_lock_of_a_killed_thread_is_given_up(self):
        source = self.tmp / "owners.c"
        source.write_text(OWNERS)
        subprocess.run(["cc", "-O2", "-Wall", "-Werror", "-o", str(self.tmp / "owners"), str(source)], check=True)
        result = subprocess.run([str(self.tmp / "owners")], capture_output=True, text=True, timeout=30,
                                env=dict(os.environ, LD_PRELOAD=str(self.lib)))
        self.assertEqual(["alive -110 1 1", "invalid -22 -22", "killed 0 c0000000 1", "forever 0 c0000000 1", "changed -11",
                          "woken 0 00000000 1", "long 0 00000000", "no lock -110 1"], result.stdout.splitlines(), result.stderr)


if __name__ == "__main__":
    unittest.main()
