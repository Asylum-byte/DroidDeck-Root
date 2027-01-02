import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / 'agent/dd-gitlab'

FAKE_GLAB = '''#!/bin/bash
printf '%s\\n' "$*" >> "$GLAB_LOG"
case "$1 $2" in
  "auth status") [ -e "$FAKE_SIGNED_IN" ] ;;
  "version ") echo "glab 1.141.0 (test)" ;;
  "api --hostname")
    case "$4" in
      user) echo '{"id": 1234, "username": "someone", "name": "Some One"}' ;;
      projects/*forks*) cat "$FAKE_FORKS" ;;
    esac ;;
  "mr create") exit 0 ;;
esac
'''


def git(cwd, *args):
    return subprocess.run(['git', '-C', str(cwd), *args], check=True, capture_output=True, text=True).stdout.strip()


class DdGitlabTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.root = root
        self.upstream = root / 'upstream.git'
        self.fork = root / 'fork.git'
        seed = root / 'seed'
        git(root, 'init', '-q', '-b', 'main', str(seed))
        git(seed, '-c', 'user.name=t', '-c', 'user.email=t@example.com', 'commit', '-q', '--allow-empty', '-m', 'base')
        self.base = git(seed, 'rev-parse', 'HEAD')
        git(seed, '-c', 'user.name=t', '-c', 'user.email=t@example.com', 'commit', '-q', '--allow-empty', '-m', 'newer on main')
        git(root, 'clone', '-q', '--bare', str(seed), str(self.upstream))
        git(root, 'init', '-q', '--bare', str(self.fork))
        self.checkout = root / 'DroidDeck'
        git(root, 'clone', '-q', str(self.upstream), str(self.checkout))
        git(self.checkout, 'remote', 'set-url', 'origin', 'https://github.com/Droid-Deck/DroidDeck.git')
        self.glab = root / 'bin/glab'
        self.glab.parent.mkdir()
        self.glab.write_text(FAKE_GLAB)
        self.glab.chmod(0o755)
        self.signed_in = root / 'signed-in'
        self.signed_in.write_text('')
        self.forks = root / 'forks.json'
        self.forks.write_text(json.dumps([{'path_with_namespace': 'someone/DroidDeck', 'http_url_to_repo': str(self.fork)}]))
        self.log = root / 'glab.log'
        home = root / 'home'
        home.mkdir()
        self.env = {
            **os.environ, 'HOME': str(home), 'DD_CHECKOUT': str(self.checkout), 'DD_GLAB': str(self.glab),
            'DD_UPSTREAM_URL': str(self.upstream), 'GLAB_LOG': str(self.log), 'FAKE_SIGNED_IN': str(self.signed_in),
            'FAKE_FORKS': str(self.forks), 'GIT_CONFIG_GLOBAL': str(home / '.gitconfig'), 'GIT_CONFIG_NOSYSTEM': '1',
        }

    def tearDown(self):
        self.tmp.cleanup()

    def run_script(self, *args):
        return subprocess.run(['bash', str(SCRIPT), *args], env=self.env, capture_output=True, text=True, timeout=30)

    def test_remotes_point_origin_at_gitlab_and_add_the_fork(self):
        self.assertNotEqual(0, self.run_script('remotes', '--check').returncode)

        result = self.run_script('remotes')

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(str(self.upstream), git(self.checkout, 'remote', 'get-url', 'origin'))
        self.assertEqual(str(self.fork), git(self.checkout, 'remote', 'get-url', 'fork'))
        self.assertEqual('https://github.com/Droid-Deck/DroidDeck.git', git(self.checkout, 'remote', 'get-url', 'github'))
        self.assertEqual('1234-someone@users.noreply.gitlab.com', git(self.checkout, 'config', '--local', 'user.email'))
        self.assertEqual('Some One', git(self.checkout, 'config', '--local', 'user.name'))
        self.assertEqual(0, self.run_script('remotes', '--check').returncode)

    def test_another_origin_is_kept_as_origin_old(self):
        git(self.checkout, 'remote', 'set-url', 'origin', 'git@gitlab.com:someone/DroidDeck.git')

        self.assertEqual(0, self.run_script('remotes').returncode)

        self.assertEqual('git@gitlab.com:someone/DroidDeck.git', git(self.checkout, 'remote', 'get-url', 'origin-old'))

    def test_an_identity_the_user_set_is_kept(self):
        git(self.checkout, 'config', 'user.name', 'Mine')
        git(self.checkout, 'config', 'user.email', 'mine@example.com')

        self.assertEqual(0, self.run_script('remotes').returncode)

        self.assertEqual('mine@example.com', git(self.checkout, 'config', '--local', 'user.email'))

    def test_a_global_identity_is_kept(self):
        gitconfig = self.env['GIT_CONFIG_GLOBAL']
        git(self.root, 'config', '--file', gitconfig, 'user.name', 'Chosen Name')
        git(self.root, 'config', '--file', gitconfig, 'user.email', 'chosen@example.com')

        self.assertEqual(0, self.run_script('remotes').returncode)

        local = subprocess.run(['git', '-C', str(self.checkout), 'config', '--local', 'user.email'], capture_output=True, text=True)
        self.assertEqual('', local.stdout.strip())

    def test_remotes_drop_a_fork_push_url_elsewhere(self):
        git(self.checkout, 'remote', 'add', 'fork', 'https://github.com/someone/DroidDeck.git')
        git(self.checkout, 'config', 'remote.fork.pushurl', 'https://github.com/someone/DroidDeck.git')

        result = self.run_script('remotes')

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(str(self.fork), git(self.checkout, 'remote', 'get-url', '--push', 'fork'))

    def test_merge_request_refuses_a_fork_that_pushes_elsewhere(self):
        self.assertEqual(0, self.run_script('remotes').returncode)
        git(self.checkout, 'config', 'remote.fork.pushurl', str(self.root / 'elsewhere.git'))
        git(self.checkout, 'switch', '-q', '-c', 'fix-thing', 'origin/main')
        git(self.checkout, 'commit', '-q', '--allow-empty', '-m', 'fix: a thing')

        result = self.run_script('mr', 'fix-thing')

        self.assertNotEqual(0, result.returncode)
        self.assertIn('set up the remotes', result.stderr.lower())
        self.assertNotEqual(0, self.run_script('remotes', '--check').returncode)
        self.assertNotIn('mr create', self.log.read_text())

    def test_remotes_that_stop_early_stay_to_do(self):
        git(self.checkout, 'remote', 'add', 'fork', 'https://github.com/someone/DroidDeck.git')
        self.forks.write_text('[]')

        self.assertNotEqual(0, self.run_script('remotes').returncode)

        self.assertNotEqual(0, self.run_script('remotes', '--check').returncode)

    def test_remotes_need_a_fork_and_a_sign_in(self):
        self.forks.write_text('[]')
        result = self.run_script('remotes')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('No fork', result.stderr)

        self.signed_in.unlink()
        result = self.run_script('remotes')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('Sign in to GitLab first', result.stderr)

    def test_status_reports_the_installed_build_against_main(self):
        self.assertEqual(0, self.run_script('remotes').returncode)
        git(self.checkout, 'switch', '-q', '-c', 'fix-thing', 'origin/main')
        git(self.checkout, 'commit', '-q', '--allow-empty', '-m', 'fix: a thing')

        result = self.run_script('status', self.base)

        self.assertEqual(0, result.returncode, result.stderr)
        lines = dict(line.split('=', 1) for line in result.stdout.splitlines())
        self.assertEqual(self.base, lines['installed'])
        self.assertEqual(git(self.upstream, 'rev-parse', 'main'), lines['main'])
        self.assertEqual('1', lines['behind'])
        self.assertEqual('fix-thing', lines['branch'])
        self.assertEqual('1', lines['remotes'])

    def test_branch_from_the_installed_build_makes_a_worktree_once(self):
        result = self.run_script('branch-installed', self.base)

        self.assertEqual(0, result.returncode, result.stderr)
        short = self.base[:7]
        worktree = self.root / f'DroidDeck-lab-{short}'
        self.assertIn(f'lab/{short} at {worktree}', result.stdout)
        self.assertEqual(self.base, git(worktree, 'rev-parse', 'HEAD'))
        self.assertEqual(f'lab/{short}', git(worktree, 'branch', '--show-current'))
        again = self.run_script('branch-installed', self.base)
        self.assertEqual(0, again.returncode, again.stderr)
        self.assertIn(str(worktree), again.stdout)

    def test_branch_refuses_a_missing_commit(self):
        result = self.run_script('branch-installed', '')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('No installed commit', result.stderr)

    def test_merge_request_pushes_to_the_fork_and_opens_the_form(self):
        self.assertEqual(0, self.run_script('remotes').returncode)
        git(self.checkout, 'switch', '-q', '-c', 'fix-thing', 'origin/main')
        git(self.checkout, 'commit', '-q', '--allow-empty', '-m', 'fix: a thing', '-m', 'Why it changed.')
        git(self.checkout, 'switch', '-q', 'main')

        result = self.run_script('mr')

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(git(self.checkout, 'rev-parse', 'fix-thing'), git(self.fork, 'rev-parse', 'fix-thing'))
        create = [line for line in self.log.read_text().splitlines() if line.startswith('mr create')]
        self.assertEqual(1, len(create))
        self.assertIn('--repo droiddeck/DroidDeck --head someone/DroidDeck --source-branch fix-thing --target-branch main', create[0])
        self.assertIn('--title fix: a thing --description Why it changed. --push=false --web', create[0])

    def test_merge_request_needs_the_remotes(self):
        git(self.checkout, 'switch', '-q', '-c', 'fix-thing')
        git(self.checkout, '-c', 'user.name=t', '-c', 'user.email=t@example.com', 'commit', '-q', '--allow-empty', '-m', 'fix: a thing')
        result = self.run_script('mr', 'fix-thing')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('Set up the remotes first', result.stderr)
        self.assertFalse(self.log.exists() and 'mr create' in self.log.read_text())


if __name__ == '__main__':
    unittest.main()
