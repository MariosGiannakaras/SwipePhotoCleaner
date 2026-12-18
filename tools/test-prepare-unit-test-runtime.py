"""Exercise the isolated pinned unit-runtime retry, without Gradle or network."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

TOOLS = Path(__file__).resolve().parent
ARTIFACT = 'nativeruntime-dist-compat-1.0.20.jar'
URL = ('https://repo.maven.apache.org/maven2/org/robolectric/'
       'nativeruntime-dist-compat/1.0.20/' + ARTIFACT)
TASK = "Execution failed for task ':app:prepareD24UnitTestRuntime'."
CONFIG = "Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'."
DOWNLOAD = f'Could not download {ARTIFACT} (org.robolectric:nativeruntime-dist-compat:1.0.20)'
RATE_LIMIT = f"Could not GET '{URL}'. Received status code 429 from server: Too Many Requests"
FAILURE = '\n'.join((TASK, CONFIG, DOWNLOAD, RATE_LIMIT))
READY = 'D24_UNIT_TEST_RUNTIME_READY artifacts=42'


class PrepareUnitRuntimeTest(unittest.TestCase):
    def run_mock(self, *, failure=FAILURE, extra='', success=2, exit_code=1, ready=READY, args=()):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'tools').mkdir()
            shutil.copy(TOOLS / 'prepare-unit-test-runtime.sh', root / 'tools')
            commands = {
                'gradle': '''#!/bin/bash
set -euo pipefail
[[ "$*" == "$EXPECTED_ARGS" ]]
echo gradle >> "$TRACE"
if [[ $(grep -c '^gradle$' "$TRACE") -ge "$SUCCESS" ]]; then
    printf '%s\\n' "$READY"
    exit 0
fi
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
            expected = ('-I tools/d24-android-test-runtime.init.gradle :app:prepareD24UnitTestRuntime '
                        '--no-configuration-cache --no-daemon --max-workers=2 --console=plain --info --stacktrace')
            result = subprocess.run(['bash', str(root / 'tools/prepare-unit-test-runtime.sh'), *args],
                                    cwd=root, capture_output=True, text=True, timeout=10,
                                    env=dict(os.environ, PATH=f'{root}:{os.environ["PATH"]}',
                                             TRACE=str(trace), FAILURE=failure, EXTRA=extra, READY=ready,
                                             SUCCESS=str(success), EXIT_CODE=str(exit_code), EXPECTED_ARGS=expected))
            return result, trace.read_text().splitlines() if trace.exists() else []

    def test_success_and_exact_retry(self):
        for success, calls in ((1, ['gradle']), (2, ['gradle', 'sleep 30', 'gradle']),
                               (3, ['gradle', 'sleep 30', 'gradle', 'sleep 90', 'gradle'])):
            for extra in ('', f'Failed to get resource: GET. [HTTP 429: {URL})]'):
                with self.subTest(success=success, extra=extra):
                    result, actual = self.run_mock(success=success, extra=extra)
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                    self.assertEqual(actual, calls)

    def test_exhaustion(self):
        result, calls = self.run_mock(success=99)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(calls, ['gradle', 'sleep 30', 'gradle', 'sleep 90', 'gradle'])
        self.assertIn('exhausted 3 attempts', result.stdout)

    def test_permanent_or_mixed_failure_never_retried(self):
        for changes in (dict(failure=FAILURE.replace('429', '404')),
                        dict(failure=FAILURE.replace('429', '503')),
                        dict(failure=FAILURE.replace(URL, URL + '.other')),
                        dict(failure=FAILURE.replace('GET', 'HEAD')),
                        dict(failure=FAILURE.replace(TASK, 'different task')),
                        dict(failure=FAILURE.replace(CONFIG, 'different configuration')),
                        dict(failure=FAILURE.replace(DOWNLOAD, 'different artifact')),
                        dict(exit_code=124), dict(exit_code=137),
                        dict(extra='Dependency verification failed'),
                        dict(extra='AmbiguousArtifactsFailure'),
                        dict(extra='ArtifactSelectionException'),
                        dict(extra="However we cannot choose between the following variants of project ':app':"),
                        dict(failure=TASK + '\n' + CONFIG + '\nAmbiguousArtifactsFailure'),
                        dict(extra='Could not find org.example:missing:1.'),
                        dict(extra='Could not download other.jar (org.example:other:1)'),
                        dict(extra='Execution failed for task ":app:lintDebug"'),
                        dict(extra='Failed to get resource: GET. [HTTP 429: https://example.invalid/other.jar)]'),
                        dict(extra=f'Failed to get resource: GET. [HTTP 503: {URL})]')):
            with self.subTest(changes=changes):
                result, calls = self.run_mock(**changes)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, ['gradle'])

    def test_readiness_and_arguments(self):
        for ready in ('', 'D24_UNIT_TEST_RUNTIME_READY artifacts=0'):
            result, calls = self.run_mock(success=1, ready=ready)
            self.assertEqual(result.returncode, 1)
            self.assertEqual(calls, ['gradle'])
        result, calls = self.run_mock(args=('--offline',))
        self.assertEqual(result.returncode, 2)
        self.assertEqual(calls, [])


if __name__ == '__main__':
    unittest.main(verbosity=2)
