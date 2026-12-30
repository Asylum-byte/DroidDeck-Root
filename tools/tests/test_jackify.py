import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
J = runpy.run_path(str(BIN / "droiddeck-jackify"))["main"].__globals__


class Jackify(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def plasmashell(self, pid, env):
        entry = self.root / "proc" / str(pid)
        entry.mkdir(parents=True)
        (entry / "cmdline").write_bytes(b"/usr/bin/plasmashell\0--no-respawn\0")
        (entry / "environ").write_bytes(b"\0".join(f"{k}={v}".encode() for k, v in env.items()))

    def test_takes_the_display_from_the_desktop_shell(self):
        (self.root / "proc/7").mkdir(parents=True)
        (self.root / "proc/7/cmdline").write_bytes(b"/usr/bin/bash\0")
        self.plasmashell(9, {"DD_DESKTOP": "1", "DISPLAY": ":1", "DD_LAUNCH_DIR": "/tmp/launch", "SECRET": "x"})
        env = J["desktop_environment"]({"HOME": "/root"}, proc=self.root / "proc", wait=0)
        self.assertEqual(":1", env["DISPLAY"])
        self.assertEqual("/tmp/launch", env["DD_LAUNCH_DIR"])
        self.assertNotIn("SECRET", env)

    def test_waits_for_a_desktop_that_has_a_display(self):
        self.plasmashell(9, {"DD_DESKTOP": "1"})
        with self.assertRaises(ValueError):
            J["desktop_environment"]({}, proc=self.root / "proc", wait=0)

    def image(self):
        app = self.root / "app-dir"
        (app / "app").mkdir(parents=True)
        (app / "app/AppRun").write_text("")
        (self.root / "proc").mkdir(exist_ok=True)
        return app

    def runner(self, code=None):
        class Runner:
            def wait(self, timeout):
                if code is None:
                    raise J["subprocess"].TimeoutExpired("runner", timeout)
                return code
        return Runner()

    def start(self, app, popen):
        with mock.patch.dict(os.environ, {"XDG_CACHE_HOME": str(self.root / "cache")}):
            return J["start"](app, env={"PATH": "/usr/bin"}, popen=popen, proc=self.root / "proc", early=0)

    def test_start_runs_the_image_with_the_steam_guard_first_on_path(self):
        app = self.image()
        calls = []
        self.assertEqual(0, self.start(app, lambda argv, **kw: calls.append((argv, kw)) or self.runner()))
        argv, kw = calls[0]
        self.assertEqual([J["RUN"], str(app)], argv)
        guard = kw["env"]["PATH"].split(os.pathsep)[0]
        self.assertEqual(Path(guard) / "pkill", self.root / "cache/droiddeck/jackify-bin/pkill")
        self.assertTrue((Path(guard) / "pkill").is_symlink())
        self.assertTrue(kw["start_new_session"])

    def test_start_holds_the_lock_while_it_launches(self):
        app = self.image()

        def popen(argv, **kw):
            with open(self.root / "cache/droiddeck/jackify.lock") as other:
                with self.assertRaises(BlockingIOError):
                    J["fcntl"].flock(other, J["fcntl"].LOCK_EX | J["fcntl"].LOCK_NB)
            return self.runner()
        self.assertEqual(0, self.start(app, popen))

    def test_start_reports_a_runner_that_ends_at_once(self):
        self.assertEqual(5, self.start(self.image(), lambda argv, **kw: self.runner(126)))

    def test_start_brings_no_second_copy(self):
        app = self.image()
        entry = self.root / "proc/42"
        entry.mkdir()
        (entry / "cmdline").write_bytes(b"/bin/bash\0" + J["RUN"].encode() + b"\0" + str(app).encode() + b"\0")
        self.assertEqual(0, self.start(app, lambda *a, **k: self.fail("started")))

    def test_start_refuses_a_folder_without_an_imported_image(self):
        self.assertEqual(3, J["start"](self.root, env={}, popen=lambda *a, **k: self.fail("started")))

    def test_closing_steam_asks_the_client_and_waits_for_it(self):
        state = iter([True, True, False, False])
        asked = []
        self.assertEqual(0, J["close_steam"](wait=5, running=lambda: next(state), ask=asked.append))
        self.assertEqual(1, len(asked))

    def test_steam_is_found_by_its_web_helper_in_proc(self):
        proc = self.root / "proc-steam"
        (proc / "12").mkdir(parents=True)
        (proc / "12" / "cmdline").write_bytes(b"/bin/bash\0" + b"/usr/bin/sleep\0")
        (proc / "self").mkdir()
        self.assertFalse(J["steam_running"](proc))
        (proc / "40").mkdir()
        (proc / "40" / "cmdline").write_bytes(b"/opt/steam/ubuntu12_64/steamwebhelper\0--type=renderer\0")
        self.assertTrue(J["steam_running"](proc))

    def test_closing_steam_answers_within_jackifys_15_second_timeout(self):
        self.assertLess(J["STEAM_WAIT"], 15)

    def test_closing_steam_that_is_not_running_matches_nothing_like_pkill(self):
        self.assertEqual(1, J["close_steam"](running=lambda: False, ask=lambda _: self.fail("asked")))

    def test_other_pkill_calls_go_to_the_real_pkill(self):
        with mock.patch.object(os, "execv") as execv:
            J["pkill"](["-f", "something"])
        execv.assert_called_once_with(J["PKILL"], [J["PKILL"], "-f", "something"])


if __name__ == "__main__":
    unittest.main()
