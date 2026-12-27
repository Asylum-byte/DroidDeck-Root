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

    def test_start_runs_the_image_with_the_steam_guard_first_on_path(self):
        app = self.root / "app-dir"
        (app / "app").mkdir(parents=True)
        (app / "app/AppRun").write_text("")
        calls = []
        with mock.patch.dict(os.environ, {"XDG_CACHE_HOME": str(self.root / "cache")}):
            self.assertEqual(0, J["start"](app, env={"PATH": "/usr/bin"}, popen=lambda argv, **kw: calls.append((argv, kw))))
        argv, kw = calls[0]
        self.assertEqual([J["RUN"], str(app)], argv)
        guard = kw["env"]["PATH"].split(os.pathsep)[0]
        self.assertEqual(Path(guard) / "pkill", self.root / "cache/droiddeck/jackify-bin/pkill")
        self.assertTrue((Path(guard) / "pkill").is_symlink())
        self.assertTrue(kw["start_new_session"])

    def test_start_refuses_a_folder_without_an_imported_image(self):
        self.assertEqual(3, J["start"](self.root, env={}, popen=lambda *a, **k: self.fail("started")))

    def test_closing_steam_asks_the_client_and_waits_for_it(self):
        state = iter([True, True, False])
        asked = []
        self.assertEqual(0, J["close_steam"](wait=5, running=lambda: next(state), ask=lambda: asked.append(1)))
        self.assertEqual([1], asked)

    def test_closing_steam_that_is_not_running_matches_nothing_like_pkill(self):
        self.assertEqual(1, J["close_steam"](running=lambda: False, ask=lambda: self.fail("asked")))

    def test_other_pkill_calls_go_to_the_real_pkill(self):
        with mock.patch.object(os, "execv") as execv:
            J["pkill"](["-f", "something"])
        execv.assert_called_once_with(J["PKILL"], [J["PKILL"], "-f", "something"])


if __name__ == "__main__":
    unittest.main()
