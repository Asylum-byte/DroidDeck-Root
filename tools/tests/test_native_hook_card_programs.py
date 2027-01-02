import os
import signal
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

from tools.tests.test_native_hook_proton_on_card import HOOK_BUILD
from tools.tests.test_usr2_preload import runner

PROBE = r"""
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static const char *kind(mode_t mode) { return S_ISLNK(mode) ? "link" : S_ISREG(mode) ? "file" : "other"; }

static void look(const char *name) {
  char path[PATH_MAX], out[PATH_MAX];
  struct stat st;
  struct statx sx;
  snprintf(path, sizeof(path), "/lib/%s", name);
  int dir = open("/lib", O_RDONLY | O_DIRECTORY);
  printf("%s lstat\t%s", name, lstat(path, &st) ? "fails" : kind(st.st_mode));
  printf(" %ld\n", (long)st.st_size);
  printf("%s fstatat\t%s\n", name, fstatat(dir, name, &st, AT_SYMLINK_NOFOLLOW) ? "fails" : kind(st.st_mode));
  printf("%s statx\t%s\n", name, statx(dir, name, AT_SYMLINK_NOFOLLOW, STATX_BASIC_STATS, &sx) ? "fails" : kind(sx.stx_mode));
  ssize_t n = readlink(path, out, sizeof(out) - 1);
  out[n < 0 ? 0 : n] = 0;
  printf("%s readlink\t%s\n", name, n < 0 ? errno == EINVAL ? "no link" : "fails" : out);
  n = readlinkat(dir, name, out, sizeof(out) - 1);
  out[n < 0 ? 0 : n] = 0;
  printf("%s readlinkat\t%s\n", name, n < 0 ? errno == EINVAL ? "no link" : "fails" : out);
  printf("%s nofollow\t%s\n", name, open(path, O_RDONLY | O_NOFOLLOW) >= 0 ? "opens" : errno == ELOOP ? "loop" : "fails");
  printf("%s nofollow, relative\t%s\n", name, openat(dir, name, O_RDONLY | O_NOFOLLOW) >= 0 ? "opens" : errno == ELOOP ? "loop" : "fails");
  int at = openat(dir, name, O_PATH | O_NOFOLLOW);
  printf("%s path\t%s\n", name, at < 0 || fstat(at, &st) ? "fails" : kind(st.st_mode));
  printf("%s realpath\t%s\n", name, realpath(path, out) ? out : "fails");
  printf("%s realpath, relative\t%s\n", name, chdir("/lib") == 0 && realpath(name, out) ? out : "fails");
  char folder[PATH_MAX];
  snprintf(folder, sizeof folder, "%s/", name);
  printf("%s realpath, as a folder\t%s\n", name, realpath(folder, out) ? out : "fails");
  struct { unsigned long long flags, mode, resolve; } how = {O_RDONLY | O_NOFOLLOW, 0, 0};
  int (*openat2)(int, const char *, void *, size_t) = (int (*)(int, const char *, void *, size_t))dlsym(RTLD_DEFAULT, "openat2");
  printf("%s openat2\t%s\n", name, openat2(dir, name, &how, sizeof(how)) >= 0 ? "opens" : errno == ELOOP ? "loop" : "fails");
  DIR *all = opendir("/lib");
  for (struct dirent *e; (e = readdir(all));)
    if (!strcmp(e->d_name, name)) printf("%s readdir\t%s\n", name, e->d_type == DT_LNK ? "link" : e->d_type == DT_REG ? "file" : "other");
  closedir(all);
}

int main(int argc, char **argv) {
  for (int i = 1; i < argc; i++) look(argv[i]);
  return 0;
}
"""


READS = r"""
#include <fcntl.h>
#include <stdio.h>
#include <sys/stat.h>
#include <unistd.h>

int main(int argc, char **argv) {
  for (int i = 1; i < argc; i++) {
    char text[16] = "";
    struct stat st;
    int fd = open(argv[i], O_RDONLY);
    if (fd < 0 || read(fd, text, sizeof(text) - 1) < 0) snprintf(text, sizeof(text), "fails");
    printf("%s %ld\n", text, stat(argv[i], &st) ? -1L : (long)st.st_size);
  }
  return 0;
}
"""
LOG_WRITER = HOOK_BUILD.parents[1] / "linuxfs/log-writer/log_writer.c"


class NativeHookCardProgramsTest(unittest.TestCase):
    """A large file whose contents the app keeps on a card is a link inside, and a file to every program."""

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
        (tmp / "reads.c").write_text(READS)
        for name, source in (("reads", tmp / "reads.c"), ("writer", LOG_WRITER)):
            subprocess.run([cls.cc, "-O1", "-o", str(tmp / name), str(source)], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def seen(self, folder):
        with tempfile.TemporaryDirectory(dir="/tmp") as tmp:
            tmp = os.path.realpath(tmp)
            root, card = Path(tmp) / "root", Path(tmp) / folder
            card.mkdir(parents=True)
            (root / "lib").mkdir(parents=True)
            (card / "1a2b-libbig.so.1.2").write_bytes(b"x" * 5000)
            (root / "lib/libbig.so.1.2").symlink_to(card / "1a2b-libbig.so.1.2")
            (root / "lib/libbig.so").symlink_to("libbig.so.1.2")
            (root / "lib/plain").write_bytes(b"plain")
            (root / "lib/other").symlink_to("plain")
            (root / "lib/renamed-by-a-program").symlink_to(card / "1a2b-libbig.so.1.2")
            hook_env = {"DDNATV_ROOT": str(root), "DDNATV_BINDS": f"{card}:{card}", "LD_PRELOAD": str(self.hook)}
            env = {k: v for k, v in os.environ.items() if k not in hook_env}
            command = [str(self.probe), "libbig.so.1.2", "libbig.so", "plain", "other", "renamed-by-a-program"]
            if self.prefix:
                command = [*self.prefix, *(arg for key, value in hook_env.items() for arg in ("-E", f"{key}={value}")), *command]
            else:
                env.update(hook_env)
            out = subprocess.run(command, env=env, capture_output=True, text=True, timeout=120)
            self.assertEqual(0, out.returncode, out.stdout + out.stderr)
            said = {}
            for line in out.stdout.splitlines():
                what, result = line.split("\t")
                name, _, how = what.partition(" ")
                said.setdefault(name, {})[how] = result
            return said, str(card)

    def test_files_open_through_the_folder_that_the_log_writer_keeps_open(self):
        with tempfile.TemporaryDirectory(dir="/tmp") as tmp:
            tmp = Path(os.path.realpath(tmp))
            root, files = tmp / "root", tmp / "storage/1234-ABCD/Android/data/com.example/files"
            for folder in (root / "lib", root / "run/droiddeck", files / "programs", files / "proton/Some Proton"):
                folder.mkdir(parents=True)
            (files / "programs/1a-big").write_text("program")
            (files / "proton/Some Proton/2b-big.dll").write_text("library")
            (root / "lib/big").symlink_to(files / "programs/1a-big")
            (root / "lib/big.dll").symlink_to(files / "proton/Some Proton/2b-big.dll")
            (root / "lib/link.dll").symlink_to(root / "lib/big.dll")
            hook_env = {"DDNATV_ROOT": str(root), "LD_PRELOAD": str(self.hook),
                        "DDNATV_BINDS": "|".join(f"{files / f}:{files / f}" for f in ("programs", "proton"))}
            env = {k: v for k, v in os.environ.items() if k not in hook_env}
            wrap = []
            if self.prefix:
                wrap = [*self.prefix, *(arg for key, value in hook_env.items() for arg in ("-E", f"{key}={value}"))]
            else:
                env.update(hook_env)

            def read():
                command = [*wrap, str(Path(self.tmp.name) / "reads"), "/lib/big", "/lib/big.dll", "/lib/link.dll"]
                return subprocess.run(command, env=env, capture_output=True, text=True, timeout=120, check=True).stdout.splitlines()

            there, gone = ["program 7", "library 7", "library 7"], ["fails -1"] * 3
            self.assertEqual(there, read())
            with subprocess.Popen([*wrap, str(Path(self.tmp.name) / "writer"), "/lib/log", "99"], env=env, stdin=subprocess.PIPE) as writer:
                listed = root / "run/droiddeck/card"
                deadline = time.monotonic() + 60
                while time.monotonic() < deadline and not (listed.is_dir() and len(os.listdir(listed)) == 2):
                    time.sleep(0.05)
                self.assertEqual(there, read())
                files.rename(tmp / "elsewhere")
                self.assertEqual(there, read())
                writer.stdin.close()
                self.assertEqual(0, writer.wait(timeout=60))
            deadline = time.monotonic() + 60
            while time.monotonic() < deadline and read() != gone:
                time.sleep(0.05)
            self.assertEqual(gone, read())
            (tmp / "elsewhere").rename(files)
            self.assertEqual(there, read())

            # Android ends each process that has a folder of the card open when the card is taken out
            with subprocess.Popen([*wrap, str(Path(self.tmp.name) / "writer"), "/lib/log", "99"], env=env, stdin=subprocess.PIPE) as writer:
                def holder():
                    for name in os.listdir(listed):
                        try:
                            pid = int(os.readlink(listed / name).split("/")[2])
                        except FileNotFoundError:  # the new writer removes the old one's links
                            continue
                        if os.path.exists(f"/proc/{pid}/fd"):
                            return pid
                deadline = time.monotonic() + 60
                while time.monotonic() < deadline and not holder():
                    time.sleep(0.05)
                self.assertNotIn(holder(), (None, writer.pid))
                self.assertFalse([fd for fd in os.listdir(f"/proc/{writer.pid}/fd") if str(files) in os.readlink(f"/proc/{writer.pid}/fd/{fd}")])
                os.kill(holder(), signal.SIGKILL)
                self.assertEqual(there, read())
                writer.stdin.write(b"still here")
                writer.stdin.close()
                self.assertEqual(0, writer.wait(timeout=60))
            self.assertEqual("still here", (root / "lib/log").read_text())

    def test_a_file_on_the_card_is_an_ordinary_file(self):
        said, _ = self.seen("storage/1234-ABCD/Android/data/com.example/files/programs")
        self.assertEqual({"lstat": "file 5000", "fstatat": "file", "statx": "file", "readlink": "no link", "readlinkat": "no link",
                          "nofollow": "opens", "nofollow, relative": "opens", "path": "file", "realpath": "/lib/libbig.so.1.2", "realpath, relative": "/lib/libbig.so.1.2", "realpath, as a folder": "fails", "openat2": "opens",
                          "readdir": "file"},
                         said["libbig.so.1.2"])

    def test_the_systems_own_links_stay_links(self):
        said, _ = self.seen("storage/1234-ABCD/Android/data/com.example/files/programs")
        self.assertEqual({"lstat": "link 13", "fstatat": "link", "statx": "link", "readlink": "libbig.so.1.2",
                          "readlinkat": "libbig.so.1.2", "nofollow": "loop", "nofollow, relative": "loop", "path": "link",
                          "realpath": "/lib/libbig.so.1.2", "realpath, relative": "/lib/libbig.so.1.2", "realpath, as a folder": "fails", "openat2": "loop",
                          "readdir": "link"}, said["libbig.so"])
        self.assertEqual("link", said["other"]["statx"])
        self.assertEqual("/lib/plain", said["other"]["realpath"])
        self.assertEqual("fails", said["plain"]["realpath, as a folder"])
        self.assertEqual("file 5", said["plain"]["lstat"])

    def test_a_file_that_a_program_renamed_is_still_one(self):
        said, _ = self.seen("storage/1234-ABCD/Android/data/com.example/files/programs")
        self.assertEqual("file 5000", said["renamed-by-a-program"]["lstat"])
        self.assertEqual("no link", said["renamed-by-a-program"]["readlink"])
        for relative, answer in (("fstatat", "file"), ("statx", "file"), ("readlinkat", "no link")):
            self.assertEqual(answer, said["renamed-by-a-program"][relative])
        self.assertEqual("file", said["renamed-by-a-program"]["readdir"])

    def test_links_to_other_folders_of_a_card_stay_links(self):
        said, card = self.seen("storage/1234-ABCD/Android/data/com.example/files/caches")
        self.assertEqual("link", said["libbig.so.1.2"]["statx"])
        self.assertEqual(f"{card}/1a2b-libbig.so.1.2", said["libbig.so.1.2"]["readlink"])


if __name__ == "__main__":
    unittest.main()
