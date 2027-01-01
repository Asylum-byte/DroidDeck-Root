import contextlib
import io
import json
import os
import runpy
import tempfile
import unittest
from pathlib import Path
from unittest import mock

BIN = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin"
RUN = runpy.run_path(str(BIN / "droiddeck-proton-run"))
ENV = runpy.run_path(str(BIN / "droiddeck-game-env"))
TRAINERS = runpy.run_path(str(BIN / "droiddeck-trainers"))


class StorageTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.prefix = self.root / "prefix"
        self.drives = self.prefix / "pfx/dosdevices"
        self.drives.mkdir(parents=True)
        self.places = []
        for name in ("Downloads", "SD card"):
            (self.root / name).mkdir()
            self.places.append((name, str(self.root / name)))

    def desktop(self, **options):
        RUN["windows_desktop"](str(self.prefix), None, (800, 600), places=self.places, **options)

    def script(self):
        return (self.prefix / "pfx/drive_c/windows/temp/droiddeck-desktop.js").read_text()

    def test_each_folder_gets_a_drive_and_keeps_it(self):
        (self.drives / "d:").symlink_to("/somewhere/else")
        for _ in range(2):
            self.desktop()
            self.assertEqual(sorted(os.listdir(self.drives)), ["d:", "e:", "f:"])
        self.assertEqual(os.readlink(self.drives / "d:"), "/somewhere/else")
        self.assertEqual(os.readlink(self.drives / "e:"), self.places[0][1])

    def test_the_folders_are_on_the_desktop_and_in_the_start_menu(self):
        drive = self.prefix / "pfx/drive_c"
        folders = (drive / "users/Public/Desktop", drive / "ProgramData/Microsoft/Windows/Start Menu/Programs")
        self.desktop()
        for folder in folders:
            self.assertIn("D:\\".encode("utf-16-le"), (folder / "Downloads.lnk").read_bytes())
        self.assertTrue((folders[1] / "Notepad.lnk").is_file())
        self.places.pop()
        self.desktop()
        for folder in folders:
            self.assertFalse((folder / "SD card.lnk").exists())

    def test_a_program_starts_from_the_folders_drive(self):
        program = Path(self.places[0][1]) / "My Mod" / "S\u00e9tup.exe"
        self.desktop(run=str(program))
        text = self.script()
        self.assertIn(json.dumps('"D:\\My Mod\\S\u00e9tup.exe"'), text)
        self.assertIn(json.dumps("D:\\My Mod\\"), text)
        self.assertTrue(text.isascii())
        self.assertLess(text.index("My Mod"), text.index("notepad.exe"))
        self.desktop()
        self.assertNotIn("My Mod", self.script())

    def test_packages_and_batch_files_get_the_program_that_opens_them(self):
        self.assertIn(json.dumps('msiexec.exe /i "D:\\a.msi"'), RUN["desktop_script"]("D:\\a.msi"))
        self.assertIn(json.dumps('cmd.exe /c ""D:\\a b.bat""'), RUN["desktop_script"]("D:\\a b.bat"))


class NewPrefixTest(unittest.TestCase):
    def test_proton_makes_the_prefix_before_the_desktop_goes_into_it(self):
        with tempfile.TemporaryDirectory() as root:
            tool, compatdata, program = Path(root) / "tool", Path(root) / "compatdata/2596113170", Path(root) / "Setup.exe"
            tool.mkdir()
            program.write_text("")
            proton = tool / "proton"
            proton.write_text('#!/bin/sh\necho "$@" >> "$STEAM_COMPAT_DATA_PATH/runs"\n'
                              'mkdir -p "$STEAM_COMPAT_DATA_PATH/pfx/drive_c/windows"\n'
                              'export WINEPREFIX="$STEAM_COMPAT_DATA_PATH/pfx"\n'
                              'sh -c \'sleep 0.5; : > "$WINEPREFIX/user.reg"\' > /dev/null 2>&1 &\n')
            proton.chmod(0o755)
            started, registry = [], []

            def desktop(*args):
                registry.append((compatdata / "pfx/user.reg").is_file())
                return RUN["windows_desktop"](*args)

            self.addCleanup(os.chdir, os.getcwd())
            with mock.patch.dict(os.environ, {"STEAM_COMPAT_CLIENT_INSTALL_PATH": root}), \
                    mock.patch.dict(RUN["main"].__globals__, {
                        "windows_desktop": desktop,
                        "tools": lambda root: {}, "startable": lambda root, found: {"t": (str(tool), "proton")},
                        "mapping": lambda root: {}, "choose_tool": lambda *a: ("t", "test")}), \
                    mock.patch("os.execve", side_effect=lambda entry, argv, env: started.append(argv)):
                for _ in range(2):
                    RUN["main"](["--windows-desktop", "--run", str(program), "--prefix", "2596113170",
                                 "--compatdata", str(compatdata)])
            self.assertEqual((compatdata / "runs").read_text(), "waitforexitandrun cmd.exe /c exit\n")
            self.assertEqual([argv[2] for argv in started], ["explorer.exe"] * 2)
            self.assertEqual(registry, [True, True])
            self.assertIn("Setup.exe", (compatdata / "pfx/drive_c/windows/temp/droiddeck-desktop.js").read_text())


class ChosenProgramTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.addCleanup(os.chdir, os.getcwd())
        self.game = Path(tmp.name) / "Skyrim"
        (self.game / "tools").mkdir(parents=True)
        for name in ("SkyrimSE.exe", "tools/skse64_loader.exe"):
            (self.game / name).write_text("")
        self.command = ["/proton", "waitforexitandrun", str(self.game / "SkyrimSE.exe"), "-x"]
        self.env = {"STEAM_COMPAT_INSTALL_PATH": str(self.game)}

    def chosen(self, program, command=None):
        config = {"games": {"489830": {"DROIDDECK_GAME_PROGRAM": program}}}
        with contextlib.redirect_stderr(io.StringIO()):
            return ENV["chosen_program"](command or self.command, config, "489830", self.env)

    def test_the_chosen_program_keeps_the_games_arguments(self):
        target = str(self.game / "tools/skse64_loader.exe")
        self.assertEqual(self.chosen("tools/skse64_loader.exe"), self.command[:2] + [target, "-x"])
        self.assertEqual(os.path.realpath(os.getcwd()), os.path.realpath(self.game / "tools"))
        self.assertEqual(ENV["COMPANION_REPLACED"][target], self.command[2])

    def test_a_missing_program_starts_the_game(self):
        self.assertIs(self.chosen("gone.exe"), self.command)

    def test_programs_outside_the_game_are_left_alone(self):
        other = ["/proton", "run", "/steam/iscriptevaluator.exe"]
        self.assertIs(self.chosen("tools/skse64_loader.exe", other), other)


class TrainerFolderTest(unittest.TestCase):
    def test_a_folder_stands_for_every_program_in_it(self):
        game = TRAINERS["Game"]("/games/Some Game/", ["/games/Some Game/trainer.exe"])
        self.assertEqual((game.name, game.folder, game.seen), ("", "/some game/", True))
        one = TRAINERS["Game"]("/games/Some Game/Game.exe", [])
        self.assertEqual((one.name, one.folder, one.seen), ("game.exe", "/some game/", False))

    def test_a_drive_of_its_own_still_leads_to_the_games_folder(self):
        with tempfile.TemporaryDirectory() as prefix:
            os.mkdir(os.path.join(prefix, "dosdevices"))
            os.symlink("/games/Some Game", os.path.join(prefix, "dosdevices", "g:"))
            table = {"1": "C:\\windows\\system32\\services.exe", "2": "G:\\Mods\\Loader.exe"}
            with mock.patch.dict(TRAINERS["where"].__globals__, {
                    "programs": lambda: table.items(), "environment": lambda pid: {"WINEPREFIX": prefix + "/"}}):
                self.assertEqual("2", TRAINERS["Game"]("/games/Some Game/", []).pid())
                self.assertIsNone(TRAINERS["Game"]("/games/Other/", []).pid())


if __name__ == "__main__":
    unittest.main()
