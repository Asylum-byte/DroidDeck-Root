import importlib.machinery
import importlib.util
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

SCRIPT = Path(__file__).resolve().parents[1] / "linuxfs/overlay/usr/local/bin/droiddeck-game-env"


def load():
    loader = importlib.machinery.SourceFileLoader("droiddeck_game_env_fork", str(SCRIPT))
    module = importlib.util.module_from_spec(importlib.util.spec_from_loader(loader.name, loader))
    loader.exec_module(module)
    return module


class ForkGameEnvTest(unittest.TestCase):
    def setUp(self):
        self.env = load()

    def announce(self, mode):
        with tempfile.TemporaryDirectory() as run:
            env = {"XDG_RUNTIME_DIR": run, **({"DROIDDECK_FORK": mode} if mode else {})}
            with mock.patch.dict(os.environ, env), mock.patch.object(self.env.os, "fork", return_value=1), \
                    mock.patch.object(self.env, "set_game_mode", return_value=True) as resize:
                self.env.announce_game("1145360", {"DROIDDECK_GAME_SCALE": "1.5", "DD_WIDTH": "1920", "DD_HEIGHT": "1080"})
            marker = Path(run) / "droiddeck-game"
            return marker.read_text().strip() if marker.exists() else None, resize.call_args

    def test_modded_names_the_game_and_applies_its_scale(self):
        game, resize = self.announce(None)
        self.assertEqual(game, "1145360")
        self.assertEqual(resize.args[1], (1280, 720))

    def test_original_leaves_the_game_alone(self):
        self.assertEqual(self.announce("original"), (None, None))


if __name__ == "__main__":
    unittest.main()
