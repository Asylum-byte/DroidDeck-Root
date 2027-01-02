import os
from pathlib import Path
import subprocess
import tempfile
import unittest


BIN = Path(__file__).resolve().parents[1] / 'linuxfs/overlay/usr/local/bin'
SESSION = BIN / 'droiddeck-session'
STEAM_ID_BASE = 76561197960265728


class MonitorGameScreenTest(unittest.TestCase):
    def call(self, size, sizes='1608x720 1720x720\n', marker='1\n', game_display=':1',
             markers=None, active_account=None):
        source = SESSION.read_text()
        start = source.index('dd_monitor_game_screen() {')
        end = source.index('\n}\n', start) + 3
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            log = root / 'xprop.log'
            width, _, height = size.partition('x')
            for name, body in (('xprop', 'printf "%s %s\\n" "$DISPLAY" "$*" >> "$XPROP_LOG"'),
                               ('xwininfo', f'[ "$DISPLAY" = :1 ] && printf "  Width: {width}\\n  Height: {height}\\n"')):
                (root / name).write_text(f'#!/bin/bash\n{body}\n')
                (root / name).chmod(0o755)
            if sizes is not None:
                (root / 'monitor-game-size').write_text(sizes)
            for account, text in (markers or {'1': marker}).items():
                saved = root / 'Steam/userdata' / str(account) / 'config/droiddeck-game-resolution-initialized'
                saved.parent.mkdir(parents=True)
                saved.write_text(text)
            if active_account is not None:
                cfg = root / 'Steam/config/loginusers.vdf'
                cfg.parent.mkdir(parents=True)
                entries = '\n'.join(
                    f'\t"{STEAM_ID_BASE + int(a)}"\n\t{{\n\t\t"MostRecent"\t\t"{"1" if str(a) == str(active_account) else "0"}"\n\t}}'
                    for a in (markers or {'1': marker})
                )
                cfg.write_text(f'"users"\n{{\n{entries}\n}}\n')
            env = dict(os.environ, XPROP_LOG=str(log), DD_LAUNCH_DIR=directory, DISPLAY=':0',
                       STEAM_GAME_DISPLAY_0=game_display,
                       PATH=os.pathsep.join((directory, str(BIN), os.environ['PATH'])))
            result = subprocess.run(['bash', '-c', source[start:end] + f'dd_monitor_game_screen "{root}/Steam"\n'],
                                    cwd=directory, env=env, capture_output=True, text=True, timeout=5)
            self.assertEqual('', result.stderr)
            self.assertFalse((root / '--account').exists())
            return log.read_text().splitlines() if log.exists() else []

    def set_to(self, size):
        return [f':0 -root -f GAMESCOPE_XWAYLAND_MODE_CONTROL 32c -set GAMESCOPE_XWAYLAND_MODE_CONTROL 1, {size.replace("x", ", ")}, 0']

    def test_the_default_game_size_gets_the_monitors_shape(self):
        self.assertEqual(self.set_to('1720x720'), self.call('1608x720'))

    def test_the_recorded_default_is_recognised_when_the_phone_now_gives_another(self):
        self.assertEqual(self.set_to('1720x720'), self.call('1280x720', marker='1280x720\n'))
        self.assertEqual(self.set_to('1720x720'), self.call('1280x720', sizes='- 1720x720\n', marker='1280x720\n'))

    def test_another_accounts_marker_does_not_override_the_active_accounts_choice(self):
        markers = {'1': '1280x720\n', '2': '1608x720\n'}
        self.assertEqual([], self.call('1280x720', markers=markers, active_account='2'))
        self.assertEqual(self.set_to('1720x720'), self.call('1280x720', markers=markers, active_account='1'))

    def test_other_sizes_are_kept(self):
        for size in ('1920x1080', '1280x720', '1720x720'):
            with self.subTest(size):
                self.assertEqual([], self.call(size))

    def test_nothing_changes_without_a_monitor_or_a_game_display(self):
        for sizes in (None, '', '1608x720\n'):
            with self.subTest(sizes):
                self.assertEqual([], self.call('1608x720', sizes))
        for display in ('', ':0'):
            with self.subTest(display):
                self.assertEqual([], self.call('1608x720', game_display=display))


if __name__ == '__main__':
    unittest.main()
