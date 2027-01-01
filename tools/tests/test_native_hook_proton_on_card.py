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
#include <spawn.h>
#include <stdio.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;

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

static void spawned(const char *what, const char *dir, const char *path, int flags) {
  posix_spawn_file_actions_t actions;
  char *args[] = {"true", NULL};
  pid_t pid;
  posix_spawn_file_actions_init(&actions);
  if (dir) posix_spawn_file_actions_addchdir_np(&actions, dir);
  posix_spawn_file_actions_addopen(&actions, 9, path, flags, 0600);
  errno = posix_spawn(&pid, "/bin/true", &actions, NULL, args, environ);
  said(what, errno != 0);
  if (!errno) waitpid(pid, NULL, 0);
  posix_spawn_file_actions_destroy(&actions);
}

int main(int argc, char **argv) {
  const char *prefix = argv[1], *card = argv[2];
  char link[512], file[512], fresh[512], own[512], folder[512], gone[512];
  if (argc < 3) return 2;
  snprintf(link, sizeof(link), "%s/a.dll", prefix);
  snprintf(own, sizeof(own), "%s/own.dll", prefix);
  snprintf(file, sizeof(file), "%s/Build/a.dll", card);
  snprintf(fresh, sizeof(fresh), "%s/Build/new.dll", card);
  snprintf(folder, sizeof(folder), "%s/folder", prefix);
  snprintf(gone, sizeof(gone), "%s/gone.dll", prefix);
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
  opened("read, or create", open(file, O_RDONLY | O_CREAT, 0600));
  streamed("stream, create", fopen(fresh, "w"));
  streamed("stream, create, only new", fopen(fresh, "wx"));
  FILE *held = fopen(link, "r");
  streamed("stream, its own file again", freopen(NULL, "w", held));
  opened("write, from the card's folder", openat(there, "Build/a.dll", O_WRONLY | O_TRUNC));
  opened("create through a link to nothing", open(gone, O_WRONLY | O_CREAT, 0600));
  strcat(folder, "/a.dll");
  opened("write through a folder link", open(folder, O_WRONLY | O_TRUNC));
  said("remove through a folder link", unlink(folder));
  said("move away through a folder link", rename(folder, own));
  spawned("spawn, read", NULL, link, O_RDONLY);
  spawned("spawn, write", NULL, link, O_WRONLY | O_TRUNC);
  spawned("spawn, write, relative", prefix, "a.dll", O_WRONLY | O_TRUNC);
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
            (root / "prefix/folder").symlink_to(card / "Build")
            (root / "prefix/gone.dll").symlink_to(card / "Build/gone.dll")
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
        allowed = {"read", "read, or create", "stream, read", "spawn, read", "write the prefix's own", "replace the link",
                   "remove what replaced it"}
        self.assertEqual(allowed, {what for what in said if said[what] == "done"})
        self.assertEqual(23, sum(result == "refused" for result in said.values()), said)

    def test_other_folders_of_a_card_stay_writable(self):
        said, files = self.outcome("storage/1234-ABCD/Android/data/com.example/files/caches")
        self.assertEqual("done", said["write"])
        self.assertEqual("done", said["create"])
        self.assertIn("new.dll", files)


if __name__ == "__main__":
    unittest.main()
