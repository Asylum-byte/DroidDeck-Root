from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


TOOLS = Path(__file__).resolve().parents[1]
FLAGS = ["-isystem", "/usr/include/libdrm", "-I", str(TOOLS / "linuxfs/kms")]


def can_build():
    if not shutil.which("cc"):
        return False
    code = "#include <xf86drm.h>\n#include <wayland-client.h>\n"
    return subprocess.run(["cc", *FLAGS, "-fsyntax-only", "-xc", "-"], input=code, text=True, capture_output=True).returncode == 0


@unittest.skipUnless(can_build(), "needs a C compiler and the drm and wayland headers")
class KmsDisplayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.dir = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.dir.cleanup)
        cls.program = str(Path(cls.dir.name) / "kms")
        subprocess.run(["cc", *FLAGS, "-O1", "-g", "-Wall", "-Wextra", "-UNDEBUG", "-fsanitize=address,undefined", "-pthread",
                        str(TOOLS / "tests/kms_harness.c"), "-o", cls.program, "-ldl"], check=True, timeout=120)

    def run_display(self, *args):
        result = subprocess.run([self.program, *args], text=True, capture_output=True, timeout=20,
                                env={"ASAN_OPTIONS": "detect_leaks=0"})
        self.assertEqual((0, "ok\n"), (result.returncode, result.stdout), result.stderr)

    def test_a_display_without_hdr(self):
        self.run_display()

    def test_a_display_with_hdr(self):
        self.run_display("hdr")


if __name__ == "__main__":
    unittest.main()
