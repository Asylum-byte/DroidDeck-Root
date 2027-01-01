from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

PRELOAD = Path(__file__).resolve().parents[1] / "linuxfs/preload"

PROGRAM = r"""
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#define COUNT 1500
#define FOUR_GB 0x100000000ull

int main(int argc, char **argv) {
  const char *mode = argv[1];
  int dll = open(argv[2], O_RDONLY), dev = open("/dev/zero", O_RDWR), file = open(argv[3], O_RDWR);
  static unsigned char *maps[COUNT];
  size_t page = (size_t)getpagesize(), i, low = 0;
  if (dll < 0 || dev < 0 || file < 0) return 2;
  if (mmap(NULL, page, PROT_READ, MAP_PRIVATE, dll, 0) == MAP_FAILED) return 3;
  if (!strcmp(mode, "full") && mmap((void *)0x10000000ul, 0xffff0000ul - 0x10000000ul, PROT_NONE,
      MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE | MAP_FIXED_NOREPLACE, -1, 0) == MAP_FAILED) return 4;
  if (!strcmp(mode, "holes") && mmap((void *)0x10000000ul, 0xd0000000ul - 0x10000000ul, PROT_NONE,
      MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE | MAP_FIXED_NOREPLACE, -1, 0) == MAP_FAILED) return 4;
  for (i = 0; i < COUNT; i++) {
    size_t size = page * (1 + i % 7);
    maps[i] = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_SHARED, dev, 0);
    if (maps[i] == MAP_FAILED) return 5;
    memset(maps[i], (int)(i % 251), size);
    low += (uintptr_t)maps[i] + size <= FOUR_GB;
  }
  for (i = 0; i < COUNT; i++) {
    size_t size = page * (1 + i % 7);
    if (maps[i][0] != i % 251 || maps[i][size - 1] != i % 251) return 6;
  }
  printf("gpu=%zu file=%d exec=%d\n", low,
    (uintptr_t)mmap(NULL, page, PROT_READ, MAP_SHARED, file, 0) < FOUR_GB,
    (uintptr_t)mmap(NULL, page, PROT_READ, MAP_PRIVATE, dev, 0) < FOUR_GB);
  return 0;
}
"""


@unittest.skipUnless(shutil.which("gcc"), "needs gcc")
class LowGpuPreloadTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temp.cleanup)
        root = cls.root = Path(cls.temp.name)
        source = (PRELOAD / "lowgpu.c").read_text().replace("#define LG_DRM_MAJOR 226", "#define LG_DRM_MAJOR 1")
        (root / "lowgpu.c").write_text(source)
        (root / "program.c").write_text(PROGRAM)
        for folder, name in (("i386-windows", "ntdll.dll"), ("plain", "other.dll")):
            (root / folder).mkdir()
            (root / folder / name).write_bytes(b"MZ" * 4096)
        (root / "file").write_bytes(b"x" * 8192)
        subprocess.run(["gcc", "-shared", "-fPIC", "-O2", "-Wall", "-Werror", "-pthread", "-o", root / "lowgpu.so",
                        root / "lowgpu.c", PRELOAD / "fsync.c", PRELOAD / "noexec.c", "-ldl"], check=True)
        subprocess.run(["gcc", "-O1", "-o", root / "program", root / "program.c"], check=True)

    def run_program(self, mode="plain", library="i386-windows/ntdll.dll", value="1"):
        env = {"LD_PRELOAD": str(self.root / "lowgpu.so"), "PATH": "/usr/bin:/bin"}
        if value is not None:
            env["DD_LOW_GPU_MAPS"] = value
        done = subprocess.run([self.root / "program", mode, self.root / library, self.root / "file"],
                              env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(0, done.returncode, done.stderr)
        return done.stdout.strip()

    def test_a_32_bit_program_gets_every_gpu_mapping_below_4_gb(self):
        self.assertEqual("gpu=1500 file=0 exec=0", self.run_program())

    def test_occupied_addresses_are_never_taken(self):
        self.assertEqual("gpu=1500 file=0 exec=0", self.run_program("holes"))

    def test_without_room_the_drivers_own_address_is_kept(self):
        self.assertEqual("gpu=0 file=0 exec=0", self.run_program("full"))

    def test_a_64_bit_program_and_the_switch_off_change_nothing(self):
        self.assertEqual("gpu=0 file=0 exec=0", self.run_program(library="plain/other.dll"))
        for value in (None, "0"):
            self.assertEqual("gpu=0 file=0 exec=0", self.run_program(value=value))


if __name__ == "__main__":
    unittest.main()
