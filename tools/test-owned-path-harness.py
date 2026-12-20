#!/usr/bin/env python3
"""Exercise the synthetic-only all-files AppOp recovery harness without Android."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("verify-m06-owned-path.sh")
ADB = r'''#!/bin/bash
set -euo pipefail
root="$FAKE_STATE"
mode="$FAKE_MODE"
get() { if [[ -f "$root/$1" ]]; then cat "$root/$1"; fi; }
put() { printf '%s' "$2" > "$root/$1"; }
event() { printf '%s\n' "$1" >> "$root/events"; }
case "$*" in
  "shell pm grant "*) ;;
  "shell appops set --uid "*" MANAGE_EXTERNAL_STORAGE "*)
    value="${@: -1}"; put grant "$value"; event "$value"; put samples 0;;
  "shell am force-stop "*) put pid "";;
  "shell pidof "*" || true")
    if [[ "$mode" == transport ]]; then exit 7; fi
    n=$(( $(get samples) + 1 )); put samples "$n"
    if [[ "$n" == 1 || "$n" == 3 ]]; then echo 123; fi;;
  "shell am start "*) put pid 456; event live;;
  "shell pidof "*) get pid;;
  "logcat -c") put markers "";;
  "logcat -d "*) get markers;;
  "shell am instrument "*)
    joined="$*"; phase="${joined#*spc_owned_path_phase }"; phase="${phase%% *}"
    event "$phase"; [[ "$(get samples)" -ge 8 ]]
    expected=default; if [[ "$phase" == granted ]]; then expected=allow; fi
    [[ "$(get grant)" == "$expected" ]]
    if [[ "$phase" == granted && "$mode" == crash ]]; then
        echo 'INSTRUMENTATION_RESULT: shortMsg=Process crashed.'
    elif [[ "$phase" != granted || "$mode" != missing-marker ]]; then
        printf 'SPC_OWNED_PATH_%s_PASS\n' "${phase^^}" >> "$root/markers"
    fi
    echo 'OK (1 test)';;
  *) printf 'Unexpected fake adb invocation: %s\n' "$*" >&2; exit 9;;
esac
exit 0
'''


class OwnedPathHarnessTest(unittest.TestCase):
    def run_mode(self, mode):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            adb = root / "adb"
            adb.write_text(ADB)
            adb.chmod(0o755)
            sleep = root / "sleep"
            sleep.write_text("#!/bin/sh\nexit 0\n")
            sleep.chmod(0o755)
            result = subprocess.run(["bash", str(SCRIPT)], capture_output=True, text=True,
                env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                         FAKE_STATE=name, FAKE_MODE=mode), timeout=25)
            events = (root / "events").read_text().splitlines()
            return result.returncode, result.stdout + result.stderr, events

    def test_success_requires_external_grant_and_revoke_with_quiescence(self):
        code, output, events = self.run_mode("ok")
        self.assertEqual(code, 0, output)
        self.assertEqual(events, ["default", "stage", "allow", "granted", "live", "default", "revoked"])
        self.assertIn("SPC_OWNED_PATH_OFF_ON_REVOKED_PASS", output)

    def test_missing_native_marker_or_crash_fails_without_retry(self):
        for mode in ("crash", "missing-marker"):
            with self.subTest(mode=mode):
                code, output, events = self.run_mode(mode)
                self.assertNotEqual(code, 0, output)
                self.assertEqual(events, ["default", "stage", "allow", "granted"])
                self.assertNotIn("SPC_OWNED_PATH_OFF_ON_REVOKED_PASS", output)

    def test_transport_failure_cannot_be_treated_as_absent_process(self):
        code, output, events = self.run_mode("transport")
        self.assertNotEqual(code, 0, output)
        self.assertEqual(events, ["default"])
        self.assertNotIn("SPC_OWNED_PATH_OFF_ON_REVOKED_PASS", output)


if __name__ == "__main__":
    unittest.main(verbosity=2)
