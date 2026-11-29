"""Host-only tests for bounded pinned Robolectric provisioning; no Gradle/network."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
ARTIFACT = "android-all-instrumented-15-robolectric-14663667-2-i7.jar"
URL = ("https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented/"
       f"15-robolectric-14663667-2-i7/{ARTIFACT}")

MOCK = r'''#!/usr/bin/env bash
set -euo pipefail
[[ "$*" == ':app:prepareRobolectricSdk --no-daemon --console=plain --stacktrace' ]]
printf 'gradle\n' >> "$TRACE"
count="$(grep -c '^gradle$' "$TRACE")"
if [[ "$count" -ge "${MOCK_SUCCEED_ON:-99}" ]]; then
    if [[ "${MOCK_MISSING:-0}" != 1 ]]; then
        mkdir -p app/build/robolectric-sdks
        printf 'mock artifact' > "app/build/robolectric-sdks/$ARTIFACT"
    fi
    exit 0
fi
printf "Execution failed for task '%s' (registered in build file 'app/build.gradle.kts').\n" "${MOCK_TASK:-:app:prepareRobolectricSdk}"
printf " > Could not resolve all files for configuration ':app:robolectricSdkArtifact'.\n"
printf " > Could not GET '%s'. Received status code %s from server: Mock error\n" "${MOCK_URL:-$URL}" "${MOCK_HTTP:-429}"
if [[ -n "${MOCK_EXTRA:-}" ]]; then echo "$MOCK_EXTRA"; fi
exit "${MOCK_EXIT:-1}"
'''


class PrepareSdkTests(unittest.TestCase):
    def provision(self, **extra):
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            (base / "tools").mkdir()
            shutil.copy(ROOT / "tools/prepare-robolectric-sdk.sh", base / "tools")
            bin_dir = base / "bin"
            bin_dir.mkdir()
            trace = base / "trace"
            for name, script in (
                ("gradle", MOCK),
                ("sleep", '#!/usr/bin/env bash\nprintf "sleep %s\\n" "$1" >> "$TRACE"\n'),
            ):
                path = bin_dir / name
                path.write_text(script)
                path.chmod(0o755)
            env = dict(os.environ, PATH=f"{bin_dir}:{os.environ['PATH']}",
                       TRACE=str(trace), ARTIFACT=ARTIFACT, URL=URL, **extra)
            result = subprocess.run(
                ["bash", str(base / "tools/prepare-robolectric-sdk.sh")],
                env=env, cwd=base, capture_output=True, text=True, timeout=10,
            )
            return result, trace.read_text().splitlines()

    def test_cached_success_no_retry(self):
        result, calls = self.provision(MOCK_SUCCEED_ON="1")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(calls, ["gradle"])

    def test_transient_exact_download_retries_only_provisioning(self):
        for status in ("429", "500", "502", "503", "504"):
            with self.subTest(status=status):
                result, calls = self.provision(MOCK_SUCCEED_ON="3", MOCK_HTTP=status)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertEqual(calls, ["gradle", "sleep 30", "gradle", "sleep 90", "gradle"])

    def test_exhaustion_is_failure(self):
        result, calls = self.provision()
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, ["gradle", "sleep 30", "gradle", "sleep 90", "gradle"])
        self.assertIn("exhausted 3 attempts", result.stdout)

    def test_permanent_http_failure_is_not_retried(self):
        for status in ("400", "401", "403", "404", "501"):
            with self.subTest(status=status):
                result, calls = self.provision(MOCK_HTTP=status)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, ["gradle"])

    def test_wrong_url_or_task_or_exit_not_retried(self):
        for extra in (dict(MOCK_URL="https://repo.maven.apache.org/unrelated.jar"),
                      dict(MOCK_TASK=":app:compileDebugKotlin"),
                      dict(MOCK_EXIT="124"),
                      dict(MOCK_EXIT="137")):
            with self.subTest(extra=extra):
                result, calls = self.provision(**extra)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, ["gradle"])

    def test_checksum_or_other_permanent_error_not_retried(self):
        for error in ("Checksum verification failed", "Received status code 403 from server: Forbidden"):
            with self.subTest(error=error):
                result, calls = self.provision(MOCK_EXTRA=error)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, ["gradle"])

    def test_success_without_artifact_fails_closed(self):
        result, calls = self.provision(MOCK_SUCCEED_ON="1", MOCK_MISSING="1")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(calls, ["gradle"])
        self.assertIn("missing or empty", result.stdout)

    def test_workflow_order_and_pinned_artifact(self):
        build = (ROOT / "app/build.gradle.kts").read_text()
        self.assertIn("org.robolectric:android-all-instrumented:15-robolectric-14663667-2-i7", build)
        self.assertIn('layout.buildDirectory.dir("robolectric-sdks")', build)
        self.assertIn("dependsOn(prepareRobolectricSdk)", build)
        for name in ("screenshots.yml", "build-apk.yml"):
            with self.subTest(workflow=name):
                workflow = (ROOT / ".github/workflows" / name).read_text()
                self.assertIn("python3 tools/test-prepare-robolectric-sdk.py", workflow)
                provision = workflow.index("run: bash tools/prepare-robolectric-sdk.sh")
                self.assertLess(provision, workflow.index(":app:testDebugUnitTest"))
                if name == "build-apk.yml":
                    self.assertLess(workflow.index("run: bash tools/check-audit-gate.sh"), provision)
                else:
                    self.assertIn("cache-read-only: ${{ matrix.lane != 'connected' }}", workflow)
                    self.assertIn("if: matrix.lane == 'connected'\n        run: bash tools/prepare-robolectric-sdk.sh", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
