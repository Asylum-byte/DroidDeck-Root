import os
import runpy
import tempfile
import unittest
from pathlib import Path
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
R = runpy.run_path(str(BIN / "droiddeck-proton-run"))


class ReportedTest(unittest.TestCase):
    def told(self, run):
        status, told = os.pipe()
        os.environ["DD_RUNNER_STATUS_FD"] = str(told)
        try:
            code = R["reported"](run, [])
        finally:
            os.close(told)
        try:
            return code, os.read(status, 1024).decode()
        finally:
            os.close(status)

    def test_the_starter_learns_why_a_program_did_not_start(self):
        def no_proton(argv):
            R["say"]("no Proton")
            return 69

        def no_entry(argv):
            os.execve("/does/not/exist", ["x"], {})
        self.assertEqual(self.told(no_proton), (69, "no Proton"))
        code, reason = self.told(no_entry)
        self.assertEqual(code, 126)
        self.assertIn("/does/not/exist", reason)
        self.assertEqual(self.told(lambda argv: 0), (0, ""))
        self.assertNotIn("DD_RUNNER_STATUS_FD", os.environ)


class AttachPrefixTest(unittest.TestCase):
    def test_the_games_own_prefix_is_found_whatever_it_is_named(self):
        with tempfile.TemporaryDirectory() as root:
            base = Path(root) / "steamapps" / "compatdata"
            signed = base / str(2876772396 - 2 ** 32) / "pfx"
            signed.mkdir(parents=True)
            found = R["attached_prefix"](root, 2876772396)
            self.assertEqual(found, str(signed.parent))

    def test_a_prefix_in_a_second_library_is_found(self):
        with tempfile.TemporaryDirectory() as root, tempfile.TemporaryDirectory() as library:
            os.makedirs(os.path.join(root, "steamapps"))
            prefix = Path(library) / "steamapps" / "compatdata" / "12345"
            (prefix / "pfx").mkdir(parents=True)
            (Path(root) / "steamapps" / "libraryfolders.vdf").write_text(
                '"libraryfolders"\n{\n\t"0"\n\t{\n\t\t"path"\t\t"%s"\n\t}\n}' % library)
            self.assertEqual(R["attached_prefix"](root, 12345), str(prefix))

    def test_the_install_librarys_prefix_wins_over_a_stale_one(self):
        with tempfile.TemporaryDirectory() as root, tempfile.TemporaryDirectory() as library:
            os.makedirs(os.path.join(root, "steamapps"))
            (Path(root) / "steamapps" / "compatdata" / "12345" / "pfx").mkdir(parents=True)
            (Path(library) / "steamapps" / "compatdata" / "12345").mkdir(parents=True)
            (Path(library) / "steamapps" / "common" / "Game").mkdir(parents=True)
            (Path(library) / "steamapps" / "appmanifest_12345.acf").write_text(
                '"AppState" { "installdir" "Game" }')
            (Path(root) / "steamapps" / "libraryfolders.vdf").write_text(
                '"libraryfolders" { "0" { "path" "%s" } }' % library)
            self.assertEqual(R["attached_prefix"](root, 12345),
                             str(Path(library) / "steamapps" / "compatdata" / "12345"))

    def test_a_prefix_without_a_pfx_is_taken_too(self):
        with tempfile.TemporaryDirectory() as root:
            base = Path(root) / "steamapps" / "compatdata"
            plain = base / "2876772396"
            plain.mkdir(parents=True)
            self.assertEqual(R["attached_prefix"](root, 2876772396), str(plain))

    def test_a_never_used_prefix_is_the_one_to_create(self):
        with tempfile.TemporaryDirectory() as root:
            base = Path(root) / "steamapps" / "compatdata"
            self.assertEqual(R["attached_prefix"](root, 2876772396), str(base / "2876772396"))


class AttachTest(unittest.TestCase):
    """A program that joins a running game must not be started with a verb that waits for that game to end."""

    def launch(self, *options):
        with tempfile.TemporaryDirectory() as root:
            steam, tool = Path(root) / "Steam", Path(root) / "tool"
            pfx = steam / "steamapps" / "compatdata" / "4000000000" / "pfx"
            pfx.mkdir(parents=True)
            tool.mkdir()
            (tool / "proton").write_text("")
            program = Path(root) / "Trainer.exe"
            program.write_text("")
            other = Path(root) / "other"
            (other / "pfx").mkdir(parents=True)
            started = []
            names = R["main"].__globals__
            with mock.patch.dict(os.environ, {"STEAM_COMPAT_CLIENT_INSTALL_PATH": str(steam)}), \
                 mock.patch.dict(names, {"tools": lambda root: {}, "startable": lambda root, found: {"t": (str(tool), "proton")},
                                         "mapping": lambda root: {}, "choose_tool": lambda *a: ("t", "test")}), \
                 mock.patch("os.execve", side_effect=lambda entry, argv, env: started.append((argv, env))):
                argv = [option.replace("@OTHER", str(other)) for option in options]
                here = os.getcwd()
                try:
                    R["main"](argv + ["--", str(program), "-x"])
                finally:
                    os.chdir(here)
            argv, env = started[0]
            return argv[1:], os.path.relpath(env["STEAM_COMPAT_DATA_PATH"], root), str(program)

    def test_it_joins_the_games_prefix(self):
        argv, prefix, program = self.launch("--attach", "4000000000")
        self.assertEqual(argv, ["runinprefix", program, "-x"])
        self.assertEqual(prefix, "Steam/steamapps/compatdata/4000000000")

    def test_the_running_games_own_prefix_wins(self):
        self.assertEqual(self.launch("--attach", "4000000000", "--compatdata", "@OTHER")[1], "other")

    def test_a_prefix_that_is_not_there_is_not_taken(self):
        self.assertEqual(self.launch("--attach", "4000000000", "--compatdata", "/nowhere")[1],
                         "Steam/steamapps/compatdata/4000000000")


class WindowsDesktopTest(unittest.TestCase):
    def test_the_desktop_is_scaled_to_a_readable_height_and_has_the_games_folder(self):
        with tempfile.TemporaryDirectory() as prefix:
            args = R["windows_desktop"](prefix, "/games/A Game", {"DD_WIDTH": "1920", "DD_HEIGHT": "1080", "DD_GAME_WIDTH": "0"})
            self.assertEqual(args[:2], ["explorer.exe", "/desktop=shell,1280x720"])
            self.assertIn("notepad", (Path(prefix) / "pfx/drive_c" / args[3][3:].replace("\\", "/")).read_text())
            args = R["windows_desktop"](prefix, "/games/A Game", {"DD_WIDTH": "1920", "DD_HEIGHT": "1080",
                                                                  "DD_GAME_WIDTH": "854", "DD_GAME_HEIGHT": "480"})
            self.assertEqual(args[1], "/desktop=shell,854x480")
            icons = Path(prefix) / "pfx/drive_c/users/Public/Desktop"
            self.assertIn("Wine settings.lnk", os.listdir(icons))
            link = (icons / "Game files.lnk").read_bytes()
            self.assertIn(b"C:\\windows\\explorer.exe\0", link)
            self.assertIn("G:\\".encode("utf-16-le"), link)
            self.assertEqual(os.readlink(Path(prefix) / "pfx/dosdevices/g:"), "/games/A Game")

    def test_games_sharing_a_prefix_have_their_own_drives_and_a_moved_game_keeps_its_letter(self):
        with tempfile.TemporaryDirectory() as root:
            one, two, moved = (Path(root) / name for name in ("one", "two", "moved"))
            for folder in (one, two, moved):
                folder.mkdir()
            self.assertEqual([R["game_drive"](root, str(folder)) for folder in (one, two, one)], ["G:\\", "H:\\", "G:\\"])
            one.rmdir()
            self.assertEqual(R["game_drive"](root, str(moved)), "G:\\")
            self.assertEqual(os.readlink(Path(root) / "pfx/dosdevices/g:"), str(moved))

    def test_it_runs_in_the_games_prefix_with_window_frames(self):
        with tempfile.TemporaryDirectory() as root:
            tool, install, prefix = Path(root) / "tool", Path(root) / "game", Path(root) / "shared prefix"
            for folder in (tool, install):
                folder.mkdir()
            (tool / "proton").write_text("")
            target = R["Target"]("620", str(Path(root) / "own prefix"), str(install), root, "steam")
            started = []
            names = R["main"].__globals__
            here = os.getcwd()
            with mock.patch.dict(os.environ, {"STEAM_COMPAT_CLIENT_INSTALL_PATH": root}), \
                 mock.patch.dict(names, {"tools": lambda root: {}, "startable": lambda root, found: {"t": (str(tool), "proton")},
                                         "mapping": lambda root: {}, "choose_tool": lambda *a: ("t", "test"),
                                         "steam_options": lambda *a: "STEAM_COMPAT_DATA_PATH='%s' PROTON_LOG=1 %%command%% -novid" % prefix,
                                         "steam_launch": lambda *a: (target, str(install / "game.exe"), ["-steam"])}), \
                 mock.patch("os.execve", side_effect=lambda entry, argv, env: started.append((argv, env))):
                try:
                    R["main"](["--windows-desktop", "--app", "620"])
                finally:
                    os.chdir(here)
                self.assertEqual(R["main"](["--windows-desktop", "/x.exe"]), 2)
            argv, env = started[0]
            self.assertEqual(argv[1:3], ["waitforexitandrun", "explorer.exe"])
            self.assertNotIn("-novid", argv)
            self.assertEqual(env["STEAM_COMPAT_DATA_PATH"], str(prefix))
            self.assertTrue((prefix / "pfx/drive_c/users/Public/Desktop/Drive C.lnk").is_file())
            self.assertEqual(env["PROTON_LOG"], "1")
            self.assertEqual(env["SteamAppId"], "620")
            self.assertEqual(env["SteamGameId"], R["WINDOW_FRAMES_ID"])
            self.assertEqual(env["DISABLE_GAMESCOPE_WSI"], "1")


if __name__ == "__main__":
    unittest.main()
