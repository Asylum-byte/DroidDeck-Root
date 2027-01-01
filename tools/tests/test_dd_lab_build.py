import json
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / 'agent/dd-lab-build'


class LabBuildOptionsTest(unittest.TestCase):
    def run_script(self, *args):
        with tempfile.TemporaryDirectory() as tmp:
            inbox = Path(tmp) / 'agent'
            inbox.mkdir()
            env = {**os.environ, 'HOME': tmp, 'DD_AGENT': '1', 'DD_AGENT_INBOX': str(inbox)}
            env.pop('DD_LAB_DETACHED', None)
            result = subprocess.run(['bash', str(SCRIPT), *args], env=env,
                                    capture_output=True, text=True, timeout=10)
            return result, (inbox / 'lab-request').exists()

    def test_help_prints_usage_without_starting_a_build(self):
        result, requested = self.run_script('--help')
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn('Usage: dd-lab-build', result.stdout)
        self.assertFalse(requested)

    def test_unknown_options_are_refused_without_starting_a_build(self):
        result, requested = self.run_script('--bogus')
        self.assertEqual(2, result.returncode)
        self.assertIn('unknown option --bogus', result.stderr)
        self.assertFalse(requested)


class LabBuildPackageTest(unittest.TestCase):
    def test_package_override_survives_app_handoff_without_its_environment(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            inbox = root / 'agent'
            inbox.mkdir()
            cache = root / '.cache'
            env = {**os.environ, 'HOME': tmp, 'DD_AGENT': '1',
                   'DD_AGENT_INBOX': str(inbox), 'DROIDDECK_PACKAGE': 'com.example.target'}
            env.pop('DD_LAB_DETACHED', None)
            env.pop('DD_LEASE', None)
            child = subprocess.Popen(['bash', str(SCRIPT), '--prepare'], env=env,
                                     stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
            try:
                request = inbox / 'lab-request'
                deadline = time.monotonic() + 10
                while not request.exists() and child.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertTrue(request.exists())
                payload = json.loads(request.read_text())
                self.assertEqual(['--prepare', '--package=com.example.target'], payload['args'])
                progress = cache / 'dd-lab-build.json'
                progress.write_text('{"stage":"prepared"}')
                stdout, stderr = child.communicate(timeout=10)
                self.assertEqual(0, child.returncode, stdout + stderr)
            finally:
                if child.poll() is None:
                    child.kill()
                    child.communicate()

            bin_dir = root / 'bin'
            bin_dir.mkdir()
            (bin_dir / 'adb').write_text('#!/bin/sh\nexit 0\n')
            (bin_dir / 'python3').write_text(
                '#!/bin/sh\nprintf "%s" "$DROIDDECK_PACKAGE" > "$HOME/selected-package"\nexit 1\n')
            for tool in bin_dir.iterdir():
                tool.chmod(0o755)
            env.pop('DROIDDECK_PACKAGE')
            env['DD_LAB_DETACHED'] = '1'
            env['PATH'] = str(bin_dir) + os.pathsep + env['PATH']
            result = subprocess.run(['bash', str(SCRIPT), *payload['args']], env=env,
                                    capture_output=True, text=True, timeout=10, cwd=SCRIPT.parents[2])
            self.assertNotEqual(0, result.returncode)
            self.assertIn('could not read DroidDeck', result.stderr)
            self.assertEqual('com.example.target', (root / 'selected-package').read_text())

    def test_invalid_packages_are_rejected_before_handoff(self):
        with tempfile.TemporaryDirectory() as tmp:
            inbox = Path(tmp) / 'agent'
            inbox.mkdir()
            for package in ('bad;touch injected', '../other', '', 'com.example/other'):
                with self.subTest(package=package):
                    env = {**os.environ, 'HOME': tmp, 'DD_AGENT': '1', 'DD_AGENT_INBOX': str(inbox)}
                    result = subprocess.run(['bash', str(SCRIPT), '--package=' + package], env=env,
                                            capture_output=True, text=True, timeout=10)
                    self.assertNotEqual(0, result.returncode)
                    self.assertIn('invalid Android package', result.stderr)
                    self.assertFalse((inbox / 'lab-request').exists())


class LabBuildReservationTest(unittest.TestCase):
    CTL = """import json, os, signal, sys
args = sys.argv[1:]
lease = os.environ.get('DD_LEASE', '')
with open(os.environ['HOME'] + '/calls', 'a') as calls:
    calls.write(args[0] + ':' + lease + '\\n')
with open(os.environ['HOME'] + '/serials', 'a') as serials:
    serials.write(os.environ.get('ADB_SERIAL', 'unset') + '\\n')
if args[0] == os.environ.get('INTERRUPT'):
    with open(os.environ['HOME'] + '/.cache/dd-lab-build.json') as progress:
        os.kill(json.load(progress)['pid'], signal.SIGTERM)
fail = os.environ.get('FAIL')
if args[0] == fail:
    print(json.dumps({'ok': False, 'error': {'message': fail + ' refused'}}))
    sys.exit(1)
print(json.dumps({'ok': True, 'lease': 'fresh'} if args[0] == 'reserve' else {'ok': True, 'build': 'x at missing'}))
"""

    def run_build(self, *args, **extra):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            repo = root / 'repo'
            (repo / 'tools').mkdir(parents=True)
            (repo / 'tools/droiddeckctl').write_text(self.CTL)
            subprocess.run(['git', 'init', '-q', str(repo)], check=True)
            bin_dir = root / 'bin'
            bin_dir.mkdir()
            (bin_dir / 'adb').write_text('#!/bin/sh\nexit 0\n')
            (bin_dir / 'adb').chmod(0o755)
            env = {**os.environ, 'HOME': tmp, 'DD_LAB_DETACHED': '1',
                   'PATH': str(bin_dir) + os.pathsep + os.environ['PATH']}
            for name in ('DD_LEASE', 'ADB_SERIAL', 'ANDROID_SERIAL'):
                env.pop(name, None)
            env.update(extra)
            result = subprocess.run(['bash', str(SCRIPT), '--prepare', *args], env=env,
                                    capture_output=True, text=True, timeout=30, cwd=repo)
            self.serials = set((root / 'serials').read_text().split())
            return result, (root / 'calls').read_text().split()

    def test_reserves_the_device_to_read_its_state_and_releases_it(self):
        result, calls = self.run_build()
        self.assertEqual(['reserve:', 'state:fresh', 'release:fresh'], calls)
        self.assertIn('the installed build (missing)', result.stderr)

    def test_releases_the_device_when_its_state_cannot_be_read(self):
        result, calls = self.run_build(FAIL='state')
        self.assertEqual(['reserve:', 'state:fresh', 'release:fresh'], calls)
        self.assertIn('state refused', result.stderr)

    def test_reports_why_the_device_could_not_be_reserved(self):
        result, calls = self.run_build(FAIL='reserve')
        self.assertEqual(['reserve:'], calls)
        self.assertIn('reserve refused', result.stderr)

    def test_releases_the_device_when_interrupted(self):
        for command, calls in (('reserve', ['reserve:', 'release:fresh']),
                               ('state', ['reserve:', 'state:fresh', 'release:fresh'])):
            with self.subTest(command=command):
                result, made = self.run_build(INTERRUPT=command)
                self.assertEqual(143, result.returncode, result.stderr)
                self.assertEqual(calls, made)

    def test_every_device_command_targets_the_build_device(self):
        for extra, serial in (({}, '127.0.0.1:5555'), ({'ADB_SERIAL': 'chosen'}, 'chosen')):
            with self.subTest(serial=serial):
                self.run_build(**extra)
                self.assertEqual({serial}, self.serials)

    def test_keeps_a_lease_the_caller_holds(self):
        for args, extra in ((('--lease=held',), {}), ((), {'DD_LEASE': 'held'})):
            with self.subTest(args=args):
                self.assertEqual(['state:held'], self.run_build(*args, **extra)[1])

    def test_a_held_lease_survives_app_handoff(self):
        with tempfile.TemporaryDirectory() as tmp:
            inbox = Path(tmp) / 'agent'
            inbox.mkdir()
            env = {**os.environ, 'HOME': tmp, 'DD_AGENT': '1', 'DD_AGENT_INBOX': str(inbox),
                   'DROIDDECK_PACKAGE': 'com.example.target', 'DD_LEASE': 'held'}
            env.pop('DD_LAB_DETACHED', None)
            child = subprocess.Popen(['bash', str(SCRIPT)], env=env,
                                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            try:
                request = inbox / 'lab-request'
                deadline = time.monotonic() + 10
                while not request.exists() and time.monotonic() < deadline:
                    time.sleep(0.01)
                self.assertEqual(['--package=com.example.target', '--lease=held'],
                                 json.loads(request.read_text())['args'])
                (Path(tmp) / '.cache/dd-lab-build.json').write_text('{"stage":"ready"}')
                self.assertEqual(0, child.wait(timeout=10))
            finally:
                if child.poll() is None:
                    child.kill()
                    child.wait()
