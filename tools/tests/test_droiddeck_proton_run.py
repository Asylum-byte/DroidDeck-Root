import os
import runpy
import struct
import subprocess
import tempfile
import time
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


    def test_it_uses_the_display_of_the_running_game(self):
        with tempfile.TemporaryDirectory() as root:
            compatdata = Path(root) / "compatdata"
            (compatdata / "pfx").mkdir(parents=True)
            self.assertIsNone(R["display_of"](R["wine_processes"](str(compatdata))))
            game = subprocess.Popen(["sleep", "60"], env={**os.environ, "WINEPREFIX": "%s/pfx/" % compatdata, "DISPLAY": ":7"})
            self.addCleanup(game.wait)
            self.addCleanup(game.kill)
            deadline = time.monotonic() + 5
            while not R["wine_processes"](str(compatdata)) and time.monotonic() < deadline:
                time.sleep(0.01)
            program, started = Path(root) / "Trainer.exe", []
            program.write_text("")
            self.addCleanup(os.chdir, os.getcwd())
            with mock.patch.dict(os.environ, {"STEAM_COMPAT_CLIENT_INSTALL_PATH": root, "DISPLAY": ":0"}), \
                 mock.patch.dict(R["main"].__globals__, {
                     "tools": lambda root: {}, "startable": lambda root, found: {"t": (root, "proton")},
                     "mapping": lambda root: {}, "choose_tool": lambda *a: ("t", "test")}), \
                 mock.patch("os.execve", side_effect=lambda entry, argv, env: started.append(env["DISPLAY"])):
                for join in ("--attach", "--prefix"):
                    R["main"]([join, "2596113170", "--compatdata", str(compatdata), str(program)])
            self.assertEqual(started, [":7", ":0"])


class MacProgramTest(unittest.TestCase):
    MAC = b"\xcf\xfa\xed\xfe\x0c\x00\x00\x01"

    def start(self, head, staged=True):
        with tempfile.TemporaryDirectory() as tmp:
            root, game, started = Path(tmp) / "Steam", Path(tmp) / "Game", []
            proton = root / "compatibilitytools.d" / "proton"
            proton.mkdir(parents=True)
            game.mkdir()
            (game / "program").write_bytes(head)
            runtime = Path(tmp) / "machlator"
            runtime.write_text("")
            runtime.chmod(0o755 if staged else 0o644)
            place = R["compat"]()["place_mac_tool"]
            run = R["main"].__globals__
            with mock.patch.dict(run, {"startable": lambda root, found: {"proton": (str(proton), "proton")},
                                       "choose_tool": lambda *a: ("proton", "a test")}), \
                    mock.patch.dict(R["compat"](), {"place_mac_tool": lambda tools: place(tools, str(runtime))}), \
                    mock.patch.dict(os.environ, {"STEAM_COMPAT_CLIENT_INSTALL_PATH": str(root)}), \
                    mock.patch("os.chdir"), \
                    mock.patch("os.execve", side_effect=lambda entry, argv, env: started.append((argv, env))):
                code = R["main"](["--app", "2733369024", "--dir", str(game), "--options", "-windowed", "--", str(game / "program")])
            return code, [([a.replace(tmp, "") for a in argv], env["STEAM_COMPAT_DATA_PATH"].replace(tmp, "")) for argv, env in started]

    def test_a_macos_program_starts_in_machlator(self):
        launcher = "/Steam/compatibilitytools.d/.machlator/machlator-tool"
        for head in (self.MAC, b"\xca\xfe\xba\xbe\x00\x00\x00\x02", b"\xca\xfe\xba\xbf\x00\x00\x00\x02"):
            self.assertEqual(self.start(head), (None, [([launcher, "waitforexitandrun", "/Game/program", "-windowed"],
                                                        "/Steam/steamapps/compatdata/2733369024")]))

    def test_it_does_not_start_in_proton_while_machlator_is_missing(self):
        self.assertEqual(self.start(self.MAC, staged=False), (69, []))

    def test_every_other_program_starts_in_proton(self):
        for head in (b"MZ\x90\x00\x03\x00\x00\x00", b"@echo off", b"\xca\xfe\xba\xbe\x00\x00\x00\x41",
                     b"\xca\xfe\xba\xbf\x00\x00\x00\x00", b"\xca\xfe\xba\xbf\x01", self.MAC[:4], b""):
            (argv, _), = self.start(head)[1]
            self.assertEqual(argv[0], "/Steam/compatibilitytools.d/proton/proton")


class WindowsDesktopTest(unittest.TestCase):
    def test_the_desktop_fills_the_games_screen(self):
        self.assertEqual(R["desktop_size"]({}), (1280, 720))
        self.assertEqual(R["desktop_size"]({"DD_WIDTH": "1920", "DD_HEIGHT": "1080", "DD_GAME_WIDTH": "0"}), (1920, 1080))
        self.assertEqual(R["desktop_size"]({"DD_WIDTH": "1920", "DD_HEIGHT": "1080", "DD_GAME_WIDTH": "854",
                                            "DD_GAME_HEIGHT": "480"}), (854, 480))

    def bitmap(self, width, height):
        row = b"".join(bytes((x, x, x)) for x in range(width)) + b"\0" * (-width * 3 % 4)
        return struct.pack("<2sIII", b"BM", 54 + len(row) * height, 0, 54) \
            + struct.pack("<IiiHHIIiiII", 40, width, height, 1, 24, 0, len(row) * height, 0, 0, 0, 0) + row * height

    def test_the_wallpaper_is_cut_to_the_desktops_shape_around_its_middle(self):
        for size, desktop, want in (((30, 10), (160, 90), (17, 10)), ((10, 30), (100, 100), (10, 10)), ((16, 9), (1600, 900), (16, 9))):
            cut = R["cropped"](self.bitmap(*size), *desktop)
            width, height = struct.unpack_from("<ii", cut, 18)
            self.assertEqual((width, height), want)
            self.assertEqual(len(cut), 54 + (width * 3 + 3) // 4 * 4 * height)
            self.assertEqual(cut[54], (size[0] - want[0]) // 2)
        for data in (b"BM" + b"\0" * 80, self.bitmap(8, 8)[:-4]):
            with self.assertRaises(ValueError):
                R["cropped"](data, 100, 100)

    def test_the_wallpaper_never_replaces_one_the_player_chose(self):
        with tempfile.TemporaryDirectory() as root:
            picture, reg = Path(root) / "art.bmp", Path(root) / "pfx/user.reg"
            picture.write_bytes(self.bitmap(16, 9))
            reg.parent.mkdir()
            key = "[Control Panel\\\\Desktop] 1798477593\n"

            def wallpaper(before):
                reg.write_text("WINE REGISTRY Version 2\n\n" + key + before)
                done = R["set_wallpaper"](root, (1066, 600), str(picture))
                return done, [line for line in reg.read_text().splitlines() if line.startswith('"Wallpaper"=')][-1]
            ours = '"Wallpaper"="C:\\\\ProgramData\\\\DroidDeck\\\\wallpaper.bmp"'
            bnet = '"Wallpaper"="C:\\\\users\\\\steamuser\\\\AppData\\\\Local\\\\DroidDeck\\\\wallpaper-1920x1080.bmp"\n'
            for before in ('"Wallpaper"=""\n', '"Wheel"="3"\n', bnet):
                self.assertEqual(wallpaper(before), (True, ours))
            self.assertTrue((Path(root) / "pfx/drive_c/ProgramData/DroidDeck/wallpaper.bmp").is_file())
            own = '"Wallpaper"="C:\\\\mine.bmp"'
            self.assertEqual(wallpaper(own + "\n"), (False, own))
            reg.unlink()
            self.assertFalse(R["set_wallpaper"](root, (1066, 600), str(picture)))

    def test_the_desktop_has_the_games_folder(self):
        with tempfile.TemporaryDirectory() as prefix:
            args = R["windows_desktop"](prefix, "/games/A Game", (1066, 600))
            self.assertEqual(args[:2], ["explorer.exe", "/desktop=shell,1066x600"])
            drive = Path(prefix) / "pfx/drive_c"
            self.assertIn("notepad", (drive / args[3][3:].replace("\\", "/")).read_text())
            icons = drive / "users/Public/Desktop"
            self.assertEqual(len(os.listdir(icons)), 7)
            link = (icons / "Game files.lnk").read_bytes()
            self.assertIn(b"C:\\windows\\explorer.exe\0", link)
            self.assertIn("G:\\".encode("utf-16-le"), link)
            self.assertEqual(os.readlink(Path(prefix) / "pfx/dosdevices/g:"), "/games/A Game")

    def test_a_shared_prefix_gets_no_new_drive(self):
        with tempfile.TemporaryDirectory() as root:
            games, prefix = Path(root) / "games", Path(root) / "prefix"
            (games / "Some Game").mkdir(parents=True)
            (prefix / "pfx/dosdevices").mkdir(parents=True)
            (prefix / "pfx/dosdevices/e:").symlink_to(games)
            R["windows_desktop"](str(prefix), str(games / "Some Game"), (800, 600), shared=True)
            link = prefix / "pfx/drive_c/users/Public/Desktop/Game files.lnk"
            self.assertIn("E:\\Some Game".encode("utf-16-le"), link.read_bytes())
            self.assertEqual(os.listdir(prefix / "pfx/dosdevices"), ["e:"])
            R["windows_desktop"](str(prefix), None, (800, 600), shared=True)
            self.assertFalse(link.exists())

    def test_a_shared_prefix_opens_by_its_id(self):
        with tempfile.TemporaryDirectory() as root:
            tool, compatdata = Path(root) / "tool", Path(root) / "steamapps/compatdata/2596113170"
            tool.mkdir()
            (tool / "proton").write_text("")
            started = []
            here = os.getcwd()
            command = ["--windows-desktop", "--prefix", "2596113170", "--compatdata", str(compatdata)]
            with mock.patch.dict(os.environ, {"STEAM_COMPAT_CLIENT_INSTALL_PATH": root}), \
                 mock.patch.dict(R["main"].__globals__, {
                     "tools": lambda root: {}, "startable": lambda root, found: {"t": (str(tool), "proton")},
                     "mapping": lambda root: {}, "choose_tool": lambda *a: ("t", "test")}), \
                 mock.patch("os.execve", side_effect=lambda entry, argv, env: started.append((argv, env))):
                self.assertEqual(R["main"](list(command)), 2)
                (compatdata / "pfx/drive_c").mkdir(parents=True)
                try:
                    R["main"](list(command))
                finally:
                    os.chdir(here)
            argv, env = started[0]
            self.assertEqual(argv[1:3], ["waitforexitandrun", "explorer.exe"])
            self.assertEqual(env["STEAM_COMPAT_DATA_PATH"], str(compatdata))
            self.assertNotIn("DROIDDECK_DESKTOP_PROGRAM", env)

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
