"""Host-only CI transport retry contract; never invokes Gradle or an Android UI."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / 'ci-checks.sh'

class GradleRetryTest(unittest.TestCase):
    def run_check(self, messages, codes, target=None, log_glob='ci-gradle-attempt-*.log', with_args=False):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'ci-checks.sh').write_bytes(SCRIPT.read_bytes())
            # A deterministic fake Gradle process gives the same shell pipeline/exit behavior.
            (root / 'gradlew').write_text('''#!/usr/bin/env python3
from pathlib import Path
import json, sys
p=Path('calls'); i=int(p.read_text()) if p.exists() else 0; p.write_text(str(i+1))
Path('args').write_text(json.dumps(sys.argv[1:]))
v=json.loads(Path('responses').read_text()); print(v['messages'][min(i,len(v['messages'])-1)])
raise SystemExit(v['codes'][min(i,len(v['codes'])-1)])
''')
            (root / 'gradlew').chmod(0o755)
            import json
            (root / 'responses').write_text(json.dumps({'messages': messages, 'codes': codes}))
            result = subprocess.run(['bash', 'ci-checks.sh'] + ([target] if target else []), cwd=root,
                                    env={**os.environ, 'BRINK_CI_RETRY_DELAY_SECONDS': '0'},
                                    text=True, capture_output=True, timeout=10)
            calls = int((root / 'calls').read_text()) if (root / 'calls').exists() else 0
            logs = sorted((root / 'build/reports').glob(log_glob))
            outcome = (result.returncode, calls, [p.read_text() for p in logs])
            if with_args:
                args = json.loads((root / 'args').read_text()) if (root / 'args').exists() else None
                return outcome + (args,)
            return outcome

    def test_phone_is_the_default_target_and_keeps_its_tasks(self):
        code, calls, logs, args = self.run_check(['BUILD SUCCESSFUL'], [0], with_args=True)
        self.assertEqual((code, calls, len(logs)), (0, 1, 1))
        self.assertEqual(args[-4:], [':app:assembleBenchmark', ':app:testDebugUnitTest', ':app:lintDebug', ':app:bundleRelease'])

    def test_form_factors_build_tv_automotive_and_wear_with_their_own_logs(self):
        code, calls, logs, args = self.run_check(['BUILD SUCCESSFUL'], [0], target='form-factors',
                                                 log_glob='ci-gradle-form-factors-attempt-*.log', with_args=True)
        self.assertEqual((code, calls, len(logs)), (0, 1, 1))
        tasks = [arg for arg in args if arg.startswith(':')]
        self.assertEqual(tasks, [':tv:testDebugUnitTest', ':tv:assembleDebug', ':tv:lintDebug',
                                 ':automotive:assembleDebug', ':automotive:lintDebug',
                                 ':wear:protocol:test', ':wear:testDebugUnitTest', ':wear:assembleDebug', ':wear:lintDebug'])

    def test_each_companion_release_leg_builds_and_logs_its_bundle(self):
        for module in ('tv', 'automotive', 'wear'):
            target = f'{module}-release'
            code, calls, logs, args = self.run_check(
                ['BUILD SUCCESSFUL'], [0], target=target,
                log_glob=f'ci-gradle-{target}-attempt-*.log', with_args=True)
            self.assertEqual((code, calls, len(logs)), (0, 1, 1), module)
            self.assertEqual([arg for arg in args if arg.startswith(':')], [f':{module}:bundleRelease'])

    def test_ci_legs_split_the_phone_tasks_without_dropping_any(self):
        legs = {'checks': [':app:testDebugUnitTest', ':app:lintDebug'],
                'benchmark': [':app:assembleBenchmark'],
                'release': [':app:bundleRelease']}
        for target, expected in legs.items():
            code, calls, logs, args = self.run_check(['BUILD SUCCESSFUL'], [0], target=target,
                                                     log_glob=f'ci-gradle-{target}-attempt-*.log', with_args=True)
            self.assertEqual((code, calls, len(logs)), (0, 1, 1), target)
            self.assertEqual([arg for arg in args if arg.startswith(':')], expected)
        _, _, _, everything = self.run_check(['BUILD SUCCESSFUL'], [0], with_args=True)
        self.assertEqual(sorted(task for tasks in legs.values() for task in tasks),
                         sorted(arg for arg in everything if arg.startswith(':')))

    def test_form_factor_rate_limit_retries_like_the_phone_checks(self):
        transport = 'Could not GET file.jar. Received status code 429 from server'
        code, calls, logs = self.run_check([transport, 'BUILD SUCCESSFUL'], [1, 0], target='form-factors',
                                           log_glob='ci-gradle-form-factors-attempt-*.log')
        self.assertEqual((code, calls, len(logs)), (0, 2, 2))

    def test_unknown_target_fails_without_running_gradle(self):
        code, calls, _ = self.run_check(['BUILD SUCCESSFUL'], [0], target='watch')
        self.assertEqual((code, calls), (2, 0))

    def test_success_runs_once(self):
        code, calls, logs = self.run_check(['BUILD SUCCESSFUL'], [0])
        self.assertEqual((code, calls), (0, 1))
        self.assertEqual(len(logs), 1)

    def test_actual_429_download_failure_retries_and_preserves_each_attempt(self):
        error = "Caused by: HttpErrorStatusCodeException: Could not GET 'https://repo.maven.apache.org/file.jar'. Received status code 429 from server: Too Many Requests"
        code, calls, logs = self.run_check([error, 'BUILD SUCCESSFUL'], [1, 0])
        self.assertEqual((code, calls), (0, 2))
        self.assertIn(error, logs[0])
        self.assertIn('BUILD SUCCESSFUL', logs[1])

    def test_persistent_rate_limit_is_bounded_and_keeps_failure_status(self):
        code, calls, _ = self.run_check(['Could not GET file.jar. Received status code 429 from server'], [7])
        self.assertEqual((code, calls), (7, 3))

    def test_code_failure_and_arbitrary_429_text_are_not_retried(self):
        for message in ['Compilation error', 'Tests failed: handles HTTP 429', 'Lint found 1 error']:
            code, calls, _ = self.run_check([message], [3])
            self.assertEqual((code, calls), (3, 1))

    def test_real_check_failure_with_a_transport_error_is_not_retried(self):
        transport = 'Could not GET file.jar. Received status code 429 from server'
        for failure in ['Compilation error', 'There were failing tests', 'Lint found 2 errors']:
            code, calls, _ = self.run_check([transport + '\n' + failure], [5])
            self.assertEqual((code, calls), (5, 1))

    def test_permission_and_other_http_errors_are_not_retried(self):
        code, calls, _ = self.run_check(['Could not GET file.jar. Received status code 403 from server'], [4])
        self.assertEqual((code, calls), (4, 1))

if __name__ == '__main__':
    unittest.main()
