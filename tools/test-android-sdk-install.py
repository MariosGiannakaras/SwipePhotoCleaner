"""Host-only regression checks of real SDK install commands; no network or APK."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
MOCK = r'''#!/usr/bin/env bash
set -euo pipefail
[[ "$1" == "--sdk_root=$ANDROID_HOME" ]]
shift
case "$1" in
  --licenses)
    read -r answer
    [[ "$answer" == y ]]
    exit "${MOCK_LICENSE_RESULT:-0}"
    ;;
  --install)
    shift
    if [[ "$*" == "cmdline-tools;22.0 --channel=0" ]]; then
      mkdir -p "$ANDROID_HOME/cmdline-tools/22.0/bin"
      cp "$0" "$ANDROID_HOME/cmdline-tools/22.0/bin/sdkmanager"
    else
      [[ "$0" == "$ANDROID_HOME/cmdline-tools/22.0/bin/sdkmanager" ]]
      [[ "$*" == "platforms;android-37.2 build-tools;37.0.0 --channel=0" ]]
      mkdir -p "$ANDROID_HOME/platforms/android-37.2" "$ANDROID_HOME/build-tools/37.0.0"
      if [[ "${MOCK_MISSING:-}" != "platform" ]]; then
        printf jar > "$ANDROID_HOME/platforms/android-37.2/android.jar"
      fi
      if [[ "${MOCK_MISSING:-}" != "tools" ]]; then
        printf aapt > "$ANDROID_HOME/build-tools/37.0.0/aapt2"
        if [[ "${MOCK_MISSING:-}" != "permission" ]]; then
          chmod +x "$ANDROID_HOME/build-tools/37.0.0/aapt2"
        fi
      fi
    fi
    ;;
  *) exit 99 ;;
esac
'''


class SdkInstallTests(unittest.TestCase):
    def run_installer(self, version="21.0", **extra):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            if version is not None:
                manager = root / "cmdline-tools" / version / "bin" / "sdkmanager"
                manager.parent.mkdir(parents=True)
                manager.write_text(MOCK)
                manager.chmod(0o755)
            else:
                (root / "cmdline-tools").mkdir()
            env = dict(os.environ, ANDROID_HOME=directory, **extra)
            return subprocess.run(
                ["bash", str(ROOT / "tools/install-android-sdk.sh")],
                env=env, capture_output=True, text=True, timeout=10
            )

    def test_upgrade_then_install_exact_stable_minor(self):
        result = self.run_installer()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_existing_current_cli(self):
        result = self.run_installer(version="22.0")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_fail_closed_when_sdkmanager_reports_success_but_artifacts_missing(self):
        for missing in ("platform", "tools", "permission"):
            with self.subTest(missing=missing):
                result = self.run_installer(MOCK_MISSING=missing)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("::error::", result.stdout)

    def test_license_failure(self):
        self.assertEqual(self.run_installer(MOCK_LICENSE_RESULT="17").returncode, 17)

    def test_absent_sdkmanager(self):
        result = self.run_installer(version=None)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("::error::", result.stdout)

    def test_both_modules_and_workflows_use_same_sdk(self):
        for module in ("app", "m06fixture"):
            source = (ROOT / module / "build.gradle.kts").read_text()
            self.assertIn("version = release(37) { minorApiLevel = 2 }", source)
            self.assertIn('buildToolsVersion = "37.0.0"', source)
            self.assertIn("targetSdk = 37", source)
            self.assertIn("minSdk = 30", source)
        for workflow in ("screenshots.yml", "build-apk.yml"):
            source = (ROOT / ".github/workflows" / workflow).read_text()
            self.assertIn("run: bash tools/install-android-sdk.sh", source)
            self.assertIn("run: python3 tools/test-android-sdk-install.py", source)
            self.assertNotIn('"platforms;android-37"', source)


if __name__ == "__main__":
    unittest.main(verbosity=2)
