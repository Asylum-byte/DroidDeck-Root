import os
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[2] / "app/src/main/cpp/fakeinput_steam.cpp"
RING_MAGIC = 0x46494252
DESCRIPTION_MAGIC = 0x46495544
HEADER = 64
EVENT = 24
CAPACITY = 4096
DESCRIPTION = 1824

GAME = r"""
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <unistd.h>

static int play(int fd, int id, int value) {
  struct input_event play = { .type = EV_FF, .code = id, .value = value };
  return write(fd, &play, sizeof(play)) == sizeof(play) ? 0 : -1;
}

static int rumble(int fd, unsigned short strong) {
  struct ff_effect effect;
  memset(&effect, 0, sizeof(effect));
  effect.id = -1;
  effect.type = FF_RUMBLE;
  effect.u.rumble.strong_magnitude = strong;
  effect.u.rumble.weak_magnitude = 20000;
  if (ioctl(fd, EVIOCSFF, &effect) < 0) return -1;
  if (play(fd, effect.id, 1) < 0) return -1;
  return effect.id;
}

int main(int argc, char **argv) {
  int fd = open("/dev/input/event16", O_RDWR | O_NONBLOCK);
  if (fd < 0) return 1;
  if (argv[1][0] == 'l') {
    int limit = 0;
    if (ioctl(fd, EVIOCGEFFECTS, &limit) || limit != 16) return 3;
    struct ff_effect effect = { .type = FF_RUMBLE };
    for (int i = 0; i < limit; i++) {
      effect.id = -1;
      if (ioctl(fd, EVIOCSFF, &effect) || effect.id != i) return 4;
    }
    effect.id = -1;
    if (ioctl(fd, EVIOCSFF, &effect) != -1 || errno != ENOSPC) return 5;
    effect.id = 3;
    if (ioctl(fd, EVIOCSFF, &effect) || ioctl(fd, EVIOCRMFF, effect.id)) return 6;
    if (ioctl(fd, EVIOCSFF, &effect) != -1 || errno != EINVAL) return 7;
    if (ioctl(fd, EVIOCRMFF, limit) != -1 || errno != EINVAL) return 8;
    effect.id = -1;
    if (ioctl(fd, EVIOCSFF, &effect) || effect.id != 3) return 9;
    return 0;
  }
  if (argv[1][0] == 'u' || argv[1][0] == 'a') {
    int id = rumble(fd, 40000);
    if (id < 0) return 2;
    struct ff_effect effect = { .type = FF_RUMBLE, .id = argv[1][0] == 'u' ? -1 : id };
    effect.u.rumble.strong_magnitude = 12345;
    if (ioctl(fd, EVIOCSFF, &effect)) return 3;
    return play(fd, id, 0);
  }
  if (argv[1][0] == 'i') {
    int id = rumble(fd, 40000);
    if (id < 0) return 2;
    pid_t child = fork();
    if (child == 0) _exit(play(fd, id, 0) != 0);
    int status;
    return child < 0 || waitpid(child, &status, 0) != child || !WIFEXITED(status) || WEXITSTATUS(status);
  }
  if (argv[1][0] == 'r') {
    int id = rumble(fd, 40000);
    if (id < 0) return 2;
    close(fd);
    fd = open("/dev/input/event16", O_RDWR | O_NONBLOCK);
    return fd < 0 || play(fd, id, 1);
  }
  if (argv[1][0] == 's') {
    int id = rumble(fd, 40000);
    int other = open("/dev/input/event16", O_RDWR | O_NONBLOCK);
    if (id < 0 || other < 0 || rumble(other, 30000) < 0) return 2;
    return play(fd, id, 0);
  }
  if (argv[1][0] == 'p') {
    int other = open("/dev/input/event16", O_RDWR | O_NONBLOCK);
    if (other < 0 || rumble(fd, 40000) < 0 || rumble(other, 30000) < 0) return 2;
    close(fd);
    return 0;
  }
  if (argv[1][0] == 'k') {
    pid_t child = fork();
    if (child == 0) {
      if (rumble(fd, 40000) < 0) _exit(2);
      close(fd);
      _exit(0);
    }
    int status = 0;
    waitpid(child, &status, 0);
    return WEXITSTATUS(status);
  }
  struct ff_effect effect;
  effect.id = rumble(fd, 40000);
  if (effect.id < 0) return 2;
  if (argv[1][0] == 'e') ioctl(fd, EVIOCRMFF, effect.id);
  else if (argv[1][0] == 'c') close(fd);
  else if (argv[1][0] == 'f') {
    pid_t child = fork();
    if (child == 0) {
      close(fd);
      _exit(0);
    }
    waitpid(child, NULL, 0);
  }
  return 0;
}
"""


@unittest.skipUnless(sys.platform == "linux" and shutil.which("g++") and shutil.which("gcc"), "needs Linux, gcc and g++")
class FakeinputRumbleStopTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = Path(tempfile.mkdtemp())
        cls.addClassCleanup(shutil.rmtree, cls.tmp, True)
        cls.library = cls.tmp / "libfakeinput.so"
        subprocess.run(["g++", "-shared", "-fPIC", "-O2", "-Wno-attributes", "-pthread", "-std=c++17",
                        "-static-libstdc++", "-static-libgcc", "-Wl,--exclude-libs,ALL", "-o", str(cls.library),
                        str(SOURCE), "-ldl"], check=True)
        cls.game = cls.tmp / "game"
        (cls.tmp / "game.c").write_text(GAME)
        subprocess.run(["gcc", "-o", str(cls.game), str(cls.tmp / "game.c")], check=True)
        cls.hooks = cls.tmp / "hooks"
        cls.hooks.mkdir()
        (cls.hooks / "event16").touch()
        ring = bytearray(HEADER + CAPACITY * EVENT + DESCRIPTION)
        struct.pack_into("<IIIIQQQ", ring, 0, RING_MAGIC, 2, EVENT, CAPACITY, 0, 0, 0)
        struct.pack_into("<IiHHHHI80s", ring, HEADER + CAPACITY * EVENT, DESCRIPTION_MAGIC, os.getpid(),
                         3, 0x28de, 0x11ff, 1, 16, b"Microsoft X-Box 360 pad 0")
        (cls.hooks / ".uinput-event16").write_bytes(bytes(ring))

    def packets(self, ending):
        server = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.addCleanup(server.close)
        try:
            server.bind("\0droiddeck-rumble")
        except OSError:
            self.skipTest("the rumble socket name is taken on this machine")
        server.listen(16)
        server.settimeout(0.5)
        env = dict(os.environ, LD_PRELOAD=str(self.library), FAKE_EVDEV_DIR=str(self.hooks), FAKE_EVDEV_VIBRATION="1")
        run = subprocess.run([str(self.game), ending], env=env, capture_output=True, timeout=10)
        self.assertEqual(run.returncode, 0, run.stderr)
        got = []
        while True:
            try:
                client, _ = server.accept()
            except socket.timeout:
                return got
            with client:
                got.append(struct.unpack("<4H", client.recv(8))[:3])

    def test_closing_the_controller_stops_its_held_rumble(self):
        self.assertEqual(self.packets("close")[-1], (0, 0, 0))

    def test_uploading_an_inactive_effect_leaves_the_playing_effect_in_control(self):
        self.assertEqual(self.packets("upload"), [(40000, 20000, 0xffff), (0, 0, 0)])

    def test_updating_the_playing_effect_changes_the_vibration(self):
        self.assertEqual(self.packets("active"), [(40000, 20000, 0xffff), (12345, 0, 0xffff), (0, 0, 0)])

    def test_a_child_can_explicitly_stop_the_inherited_effect(self):
        self.assertEqual(self.packets("inherited")[-1], (0, 0, 0))

    def test_erasing_the_playing_effect_stops_it(self):
        self.assertEqual(self.packets("erase")[-1], (0, 0, 0))

    def test_a_forked_child_closing_its_copy_leaves_the_parents_rumble(self):
        self.assertEqual(self.packets("fork")[-1], (40000, 20000, 0xffff))

    def test_a_child_that_plays_on_an_inherited_controller_stops_it_on_close(self):
        self.assertEqual(self.packets("kid")[-1], (0, 0, 0))

    def test_closing_an_older_handle_leaves_the_newer_rumble_on_the_slot(self):
        self.assertEqual(self.packets("pair")[-1], (30000, 20000, 0xffff))

    def test_the_advertised_effect_limit_is_enforced_and_an_erased_slot_is_reused(self):
        env = dict(os.environ, LD_PRELOAD=str(self.library), FAKE_EVDEV_DIR=str(self.hooks), FAKE_EVDEV_VIBRATION="0")
        subprocess.run([str(self.game), "limit"], env=env, check=True, timeout=10)

    def test_a_reopened_controller_cannot_replay_an_effect_from_its_previous_handle(self):
        self.assertEqual(self.packets("reopen")[-1], (0, 0, 0))

    def test_stopping_an_old_effect_leaves_another_handles_rumble_alone(self):
        self.assertEqual(self.packets("stop")[-1], (30000, 20000, 0xffff))

    def test_a_held_effect_still_plays_until_then(self):
        self.assertIn((40000, 20000, 0xffff), self.packets("keep"))


if __name__ == "__main__":
    unittest.main()
