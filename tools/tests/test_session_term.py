import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = Path(__file__).resolve().parents[1] / 'linuxfs/overlay/usr/local/bin/droiddeck-session'
SESSION_SERVICE = ROOT / 'app/src/main/java/com/droiddeck/launcher/session/SessionService.kt'
SESSION_EVENTS = ROOT / 'app/src/main/java/com/droiddeck/launcher/session/SessionEvents.kt'


class SessionTermTest(unittest.TestCase):
    def test_the_term_mode_reaches_the_shell_before_gamescope(self):
        source = SCRIPT.read_text()
        outer = source.index('unset DD_ARM_SETUP DD_ARM_WORKER')
        branch = source.index('[ "$mode" = term ]', outer)
        gamescope = source.index('exec "${gamescope_command[@]:-gamescope}"', outer)
        self.assertLess(branch, gamescope)
        self.assertIn('exec sleep', source[outer:gamescope])

    def test_the_service_names_the_terminal_mode_and_skips_the_frame_bridge(self):
        source = SESSION_SERVICE.read_text()
        self.assertIn('MODE_TERMINAL = "term"', source)
        guard = next(line for line in source.splitlines() if 'startVkBridge(guest' in line)
        self.assertIn('MODE_TERMINAL', guard)

    def test_ready_does_not_wait_for_a_frame_in_terminal_mode(self):
        self.assertIn('MODE_TERMINAL', SESSION_EVENTS.read_text())


if __name__ == '__main__':
    unittest.main()
