import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from tools.tests.test_usr2_preload import runner

HOOK_BUILD = Path(__file__).resolve().parents[1] / "nativeguest/build.sh"

PROBE = r"""
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

static void said(const char *what, int failed) {
  printf("%s\t%s\n", what, !failed ? "done" : errno == EACCES ? "refused" : strerror(errno));
}

static void opened(const char *what, int fd) {
  said(what, fd < 0);
  if (fd >= 0) close(fd);
}

static void streamed(const char *what, FILE *f) {
  said(what, f == NULL);
  if (f) fclose(f);
}

int main(int argc, char **argv) {
  const char *prefix = argv[1], *card = argv[2];
  char link[512], file[512], fresh[512], own[512];
  if (argc < 3) return 2;
  snprintf(link, sizeof(link), "%s/a.dll", prefix);
  snprintf(own, sizeof(own), "%s/own.dll", prefix);
  snprintf(file, sizeof(file), "%s/Build/a.dll", card);
  snprintf(fresh, sizeof(fresh), "%s/Build/new.dll", card);
  int dir = open(prefix, O_RDONLY | O_DIRECTORY);
  int there = open(card, O_RDONLY | O_DIRECTORY);
  opened("read", open(link, O_RDONLY));
  opened("write", open(link, O_RDWR));
  opened("empty", open(link, O_RDONLY | O_TRUNC));
  opened("write, relative", openat(dir, "a.dll", O_WRONLY));
  opened("write, its own path", open(file, O_WRONLY));
  streamed("stream, read", fopen(link, "r"));
  streamed("stream, update", fopen(link, "r+"));
  streamed("stream, append", fopen(link, "ae"));
  said("truncate", truncate(link, 0));
  said("remove", unlink(file));
  said("remove, relative", unlinkat(there, "Build/a.dll", 0));
  said("move away", rename(file, own));
  said("move onto", rename(own, file));
  opened("create", open(fresh, O_WRONLY | O_CREAT, 0600));
  opened("create, only new", open(fresh, O_WRONLY | O_CREAT | O_EXCL, 0600));
  opened("write the prefix's own", open(own, O_WRONLY));
  said("replace the link", rename(own, link));
  said("remove what replaced it", unlink(link));
  return 0;
}
"""


class NativeHookProtonOnCardTest(unittest.TestCase):
    """A card has no file rights: a prefix's links to Proton's files there must not let a program change them."""

    @classmethod
    def setUpClass(cls):
        cls.cc, cls.prefix = runner()
        if cls.cc is None:
            raise unittest.SkipTest("no aarch64 compiler and runner")
        cls.tmp = tempfile.TemporaryDirectory(dir="/tmp")
        tmp = Path(cls.tmp.name)
        cls.hook = tmp / "hook.so"
        subprocess.run(["bash", str(HOOK_BUILD), str(cls.hook), cls.cc], check=True, capture_output=True)
        (tmp / "probe.c").write_text(PROBE)
        cls.probe = tmp / "probe"
        subprocess.run([cls.cc, "-O1", "-o", str(cls.probe), str(tmp / "probe.c")], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def outcome(self, folder):
        """What each way to change a file in [folder] of the card comes to, and the file afterwards."""
        with tempfile.TemporaryDirectory(dir="/tmp") as tmp:
            tmp = os.path.realpath(tmp)
            root, card = Path(tmp) / "root", Path(tmp) / folder
            (card / "Build").mkdir(parents=True)
            (root / "prefix").mkdir(parents=True)
            shared = card / "Build/a.dll"
            shared.write_bytes(b"shared")
            (root / "prefix/a.dll").symlink_to(shared)
            (root / "prefix/own.dll").write_bytes(b"own")
            hook_env = {"DDNATV_ROOT": str(root), "DDNATV_BINDS": f"{card}:{card}", "LD_PRELOAD": str(self.hook)}
            env = {k: v for k, v in os.environ.items() if k not in hook_env}
            command = [str(self.probe), "/prefix", str(card)]
            if self.prefix:
                command = [*self.prefix, *(arg for key, value in hook_env.items() for arg in ("-E", f"{key}={value}")), *command]
            else:
                env.update(hook_env)
            out = subprocess.run(command, env=env, capture_output=True, text=True, timeout=120)
            self.assertEqual(0, out.returncode, out.stdout + out.stderr)
            files = {path.name: path.read_bytes() for path in (card / "Build").iterdir()}
            return dict(line.split("\t") for line in out.stdout.splitlines()), files

    def test_nothing_in_the_session_changes_protons_files(self):
        said, files = self.outcome("storage/1234-ABCD/Android/data/com.example/files/proton")
        self.assertEqual({"a.dll": b"shared"}, files)
        allowed = {"read", "stream, read", "write the prefix's own", "replace the link", "remove what replaced it"}
        self.assertEqual({what: "done" if what in allowed else "refused" for what in said}, said)

    def test_other_folders_of_a_card_stay_writable(self):
        said, files = self.outcome("storage/1234-ABCD/Android/data/com.example/files/caches")
        self.assertEqual("done", said["write"])
        self.assertEqual("done", said["create"])
        self.assertIn("new.dll", files)


if __name__ == "__main__":
    unittest.main()
