from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest

PRELOAD = Path(__file__).resolve().parents[1] / "linuxfs/preload"
SYSROOT = Path("/usr/aarch64-linux-gnu")

# A signed return address, then new keys, as in a process loaded from a save state.
PROGRAM = r"""
#define _GNU_SOURCE
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <unistd.h>

struct kaction { void (*handler)(int, siginfo_t *, void *); unsigned long flags; void *restorer; uint64_t mask; };
static volatile int passed;

static void handler(int sig, siginfo_t *si, void *ctx) {
  (void)sig, (void)si;
  passed++;
  ((ucontext_t *)ctx)->uc_mcontext.pc += 4;
}

__attribute__((noinline, target("branch-protection=pac-ret+leaf"))) static int returns_signed(void) {
  prctl(PR_PAC_RESET_KEYS, 0, 0, 0, 0);
  return 7;
}

int main(void) {
  int sigs[] = {SIGILL, SIGSEGV, SIGBUS};
  for (int i = 0; i < 3; i++) {
    struct kaction act = {handler, SA_SIGINFO | SA_NODEFER, 0, 1ULL << (SIGUSR1 - 1) | 1ULL << (SIGSYS - 1)}, old;
    if (syscall(SYS_rt_sigaction, sigs[i], &act, NULL, 8) != 0) return 1;
    if (syscall(SYS_rt_sigaction, sigs[i], NULL, &old, 8) != 0) return 2;
    if (old.handler != handler || old.mask != 1ULL << (SIGUSR1 - 1) || (old.flags & ~0x04000000ul) != act.flags) return 3;
  }
  if (syscall(SYS_rt_sigaction, SIGKILL, &(struct kaction){handler}, NULL, 8) != -1) return 4;
  if (returns_signed() != 7) return 5;
  if (passed) return 6;
  __asm__ volatile("udf #0");
  return passed == 1 ? 0 : 7;
}
"""


@unittest.skipUnless(shutil.which("aarch64-linux-gnu-gcc") and shutil.which("qemu-aarch64") and SYSROOT.is_dir(),
                     "needs the arm64 cross compiler and qemu-aarch64")
class PacfixPreloadTest(unittest.TestCase):
    def test_handlers_registered_with_the_raw_call_keep_old_signatures_working(self):
        with tempfile.TemporaryDirectory() as tmp:
            source, program, library = Path(tmp, "p.c"), Path(tmp, "p"), Path(tmp, "libddsession.so")
            source.write_text(PROGRAM)
            gcc = ["aarch64-linux-gnu-gcc", "-O2", "-pthread"]
            subprocess.run([*gcc, "-o", program, source], check=True)
            subprocess.run([*gcc, "-shared", "-fPIC", "-o", library, *PRELOAD.glob("*.c"), "-ldl"], check=True)
            os.mkdir(Path(tmp, "tmp"))
            result = subprocess.run(
                ["qemu-aarch64", "-cpu", "max", "-L", SYSROOT, "-E", f"LD_PRELOAD={library}", "-E", "DD_SNAPSHOTS=1",
                 "-E", f"DDNATV_ROOT={tmp}", program], capture_output=True, text=True, timeout=60)
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
