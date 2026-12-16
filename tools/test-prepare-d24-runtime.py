"""Exercise bounded provisioning retry using synthetic commands, not Gradle or network."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

TOOLS = Path(__file__).resolve().parent
URL = ('https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/'
       'compose-compiler-gradle-plugin/2.4.21/compose-compiler-gradle-plugin-2.4.21.pom')
FAILURE = ("org.gradle.api.plugins.UnknownPluginException: Plugin [id: 'org.jetbrains.kotlin.plugin.compose', "
           "version: '2.4.21', artifact: 'org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.4.21', "
           "apply: false] was not found in any of the following sources:")


class PrepareRuntimeTest(unittest.TestCase):
    def run_mock(self, *, status='429', url=URL, failure=FAILURE, extra='', method='GET',
                 exit_code='1', success='2', args=()):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'tools').mkdir()
            shutil.copy(TOOLS / 'prepare-d24-runtime.sh', root / 'tools')
            commands = {
                'gradle': '''#!/bin/bash
set -euo pipefail
[[ "$*" == "$EXPECTED_ARGS" ]]
echo gradle >> "$TRACE"
if [[ $(grep -c '^gradle$' "$TRACE") -ge "$SUCCESS" ]]; then exit 0; fi
printf 'Failed to get resource: %s. [HTTP %s: %s)]\\n' "$METHOD" "$STATUS" "$URL"
printf '%s\\n%s\\n' "$FAILURE" "$EXTRA"
exit "$EXIT_CODE"
''',
                'sleep': '#!/bin/bash\necho "sleep $1" >> "$TRACE"\n',
            }
            for name, body in commands.items():
                path = root / name
                path.write_text(body)
                path.chmod(0o755)
            trace = root / 'trace'
            expected = ' '.join(['-I', 'tools/d24-android-test-runtime.init.gradle',
                                ':app:prepareD24AndroidTestRuntime', *args,
                                '--refresh-dependencies', '--no-configuration-cache', '--no-daemon',
                                '--max-workers=2', '--console=plain', '--info', '--stacktrace'])
            result = subprocess.run(['bash', str(root / 'tools/prepare-d24-runtime.sh'), *args],
                                    cwd=root, capture_output=True, text=True, timeout=10,
                                    env=dict(os.environ, PATH=f'{root}:{os.environ["PATH"]}',
                                             TRACE=str(trace), STATUS=status, URL=url, FAILURE=failure,
                                             EXTRA=extra, METHOD=method, EXIT_CODE=exit_code, SUCCESS=success,
                                             EXPECTED_ARGS=expected))
            return result, trace.read_text().splitlines() if trace.exists() else []

    def test_success_and_exact_retry(self):
        for args in ((), ('-PspcD24HiddenOwner=true',)):
            for success, calls in (('1', ['gradle']), ('3', ['gradle', 'sleep 30', 'gradle', 'sleep 90', 'gradle'])):
                for method in ('GET', 'HEAD'):
                    with self.subTest(args=args, success=success, method=method):
                        result, actual = self.run_mock(success=success, args=args, method=method)
                        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                        self.assertEqual(actual, calls)

    def test_mixed_exact_get_and_head(self):
        result, calls = self.run_mock(method='HEAD', extra=f'Failed to get resource: GET. [HTTP 429: {URL})]')
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(calls, ['gradle', 'sleep 30', 'gradle'])

    def test_exhaustion(self):
        for method in ('GET', 'HEAD'):
            with self.subTest(method=method):
                result, calls = self.run_mock(success='99', method=method)
                self.assertEqual(result.returncode, 1)
                self.assertEqual(calls, ['gradle', 'sleep 30', 'gradle', 'sleep 90', 'gradle'])
                self.assertIn('exhausted 3 attempts', result.stdout)

    def test_unrelated_or_permanent_failure_never_retried(self):
        for changes in (dict(status='404'), dict(status='403'), dict(status='503'),
                        dict(url=URL.replace('2.4.21', '2.4.20')), dict(failure='different plugin'),
                        dict(exit_code='124'), dict(exit_code='137'), dict(method='POST'),
                        dict(method='HEAD', status='403'),
                        dict(method='HEAD', url=URL.replace('2.4.21', '2.4.20')),
                        dict(extra='Failed to get resource: GET. [HTTP 429: https://example.invalid/other.pom)]'),
                        dict(extra='Failed to get resource: HEAD. [HTTP 429: https://example.invalid/other.pom)]'),
                        dict(extra=f'Failed to get resource: HEAD. [HTTP 503: {URL})]'),
                        dict(extra='Received status code 403 from server: Forbidden'),
                        dict(extra='Dependency verification failed'),
                        dict(extra='Execution failed for task ":app:prepareD24AndroidTestRuntime"')):
            with self.subTest(changes=changes):
                result, calls = self.run_mock(**changes)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, ['gradle'])

    def test_unexpected_arguments_refused(self):
        for args in (('--offline',), ('-PspcD24HiddenOwner=true', '--offline')):
            result, calls = self.run_mock(args=args)
            self.assertEqual(result.returncode, 2)
            self.assertEqual(calls, [])


if __name__ == '__main__':
    unittest.main(verbosity=2)
