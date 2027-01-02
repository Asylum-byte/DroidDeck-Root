import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / 'linuxfs/overlay/usr/local/bin/droiddeck-session'
SOURCE = SCRIPT.read_text()
FUNCTION = SOURCE[SOURCE.index('client_single_core_matches() {'):].split('\n}\n', 1)[0] + '\n}\n'
PROGRAM_CORES = SOURCE[SOURCE.index('program_cores() {'):].split('\n}\n', 1)[0] + '\n}\n'


class ClientCoreMaskTest(unittest.TestCase):
    def matches(self, wanted, tasks):
        return subprocess.run(['bash', '-c', FUNCTION + '\nclient_single_core_matches "$@"',
                               'test', wanted, *map(str, tasks)], capture_output=True).returncode

    def test_a_mask_change_without_a_new_thread_needs_repinning(self):
        with tempfile.TemporaryDirectory() as tmp:
            tasks = [Path(tmp) / str(i) for i in (1, 2)]
            for task in tasks:
                task.mkdir()
                (task / 'status').write_text('Name:\tsteam\nCpus_allowed_list:\t7\n')
            self.assertEqual(self.matches('7', tasks), 0)
            (tasks[1] / 'status').write_text('Name:\tsteam\nCpus_allowed_list:\t0-7\n')
            self.assertEqual(self.matches('7', tasks), 1)

    def test_an_exited_thread_does_not_prevent_checking_live_threads(self):
        with tempfile.TemporaryDirectory() as tmp:
            live = Path(tmp) / '1'
            live.mkdir()
            (live / 'status').write_text('Cpus_allowed_list:\t3-6\n')
            self.assertEqual(self.matches('7', [Path(tmp) / 'gone', live]), 1)

    def test_only_the_full_cpu_list_field_counts(self):
        with tempfile.TemporaryDirectory() as tmp:
            task = Path(tmp)
            for mask, expected in [('7', 0), ('7-8', 1), ('7,9', 1), ('70', 1), ('', 1)]:
                (task / 'status').write_text('Name:\tCpus_allowed_list: 7\nCpus_allowed:\t80\n'
                                             f'Cpus_allowed_list:   {mask}\nMems_allowed_list:\t0\n')
                self.assertEqual(self.matches('7', [task]), expected, mask)

    def test_multi_core_masks_keep_the_existing_thread_count_policy(self):
        self.assertEqual(self.matches('0,1,2,3', []), 0)

    def test_only_the_steam_client_is_bound_to_the_client_cores(self):
        loop = SOURCE[SOURCE.index('-n "${DD_CLIENT_CPUS:-}" ]; then\n          for _d'):].split('then\n', 1)[1]
        loop = loop.split('\n          done\n', 1)[0] + '\n          done\n'
        self.assertIn('/proc/', loop)
        commands = {1: ['/opt/steamrtarm64/steam'], 2: ['/usr/bin/FEX', '/opt/steamrt64/steam'],
                    3: ['/opt/steamwebhelper', '--type=gpu'], 4: ['gamescope-wl', '--', 'steamrtarm64/steam'],
                    5: ['/usr/bin/Xwayland'], 6: ['/usr/bin/FEX', 'game.exe']}
        with tempfile.TemporaryDirectory(prefix='client cores ') as tmp:
            for pid, command in commands.items():
                (Path(tmp) / f'{pid}/task/{pid}').mkdir(parents=True)
                (Path(tmp) / f'{pid}/cmdline').write_bytes(b''.join(arg.encode() + b'\0' for arg in command))
            script = (FUNCTION + '\ndeclare -A _dd_pinned\ntaskset() { echo "$4"; }\n'
                      + 'DD_CLIENT_CPUS=0,1\n' + loop.replace('/proc/', '"$1"/').replace('>/dev/null 2>&1', ''))
            bound = subprocess.run(['bash', '-c', script, 'test', tmp], capture_output=True, text=True, check=True).stdout.split()
        self.assertEqual(sorted(bound), ['1', '2', '3'])

    def program_cores(self, freqs):
        with tempfile.TemporaryDirectory() as tmp:
            for i, freq in enumerate(freqs):
                cpufreq = Path(tmp) / f'cpu{i}' / 'cpufreq'
                cpufreq.mkdir(parents=True)
                (cpufreq / 'cpuinfo_max_freq').write_text(f'{freq}\n')
            script = ('command() { return 0; }\nmode=lxqt\nunset DD_PIN_CORES DD_GAME_CPUS\n'
                      + PROGRAM_CORES + '\nDD_CPU_SYSFS=$1 program_cores\n')
            return subprocess.run(['bash', '-c', script, 'test', Path(tmp).as_posix()],
                                  capture_output=True, text=True, check=True).stdout.strip()

    def test_six_plus_two_oryon_clusters_are_left_unpinned(self):
        self.assertEqual(self.program_cores([3628800] * 6 + [4742400] * 2), '')
        self.assertEqual(self.program_cores([3532800] * 6 + [4470000] * 2), '')

    def test_unknown_frequencies_do_not_hide_later_cores_or_change_the_floor(self):
        self.assertEqual(self.program_cores([2419200, '', 1804800, 'unknown', 2400000]), '0,4')
        self.assertEqual(self.program_cores([]), '')

    def test_little_efficiency_clusters_are_still_dropped(self):
        self.assertEqual(self.program_cores([2265600] * 2 + [3148800] * 5 + [3398400]), '2,3,4,5,6,7')
        self.assertEqual(self.program_cores([1804800] * 4 + [2419200] * 3 + [2841600]), '4,5,6,7')
        self.assertEqual(self.program_cores([1804800] * 6 + [2208000] * 2), '6,7')


if __name__ == '__main__':
    unittest.main()
