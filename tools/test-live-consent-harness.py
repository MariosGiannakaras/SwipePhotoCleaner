#!/usr/bin/env python3
"""Exercise live-consent shell handoffs without device, APK or network."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("verify-m06-live-consent-revocation.sh").resolve()
ADB = r'''#!/usr/bin/env python3
import os
from pathlib import Path
import sys
import time

root = Path(os.environ["FAKE_STATE"])
mode = os.environ["FAKE_MODE"]
args = sys.argv[1:]
def put(name, value="1"):
    (root / name).write_text(value)
def get(name, default=""):
    p = root / name
    return p.read_text() if p.exists() else default
def event(name):
    with (root / "events").open("a") as f:
        f.write(name + "\n")

if args[0] == "install":
    pass
elif args[:2] == ["logcat", "-c"]:
    pass
elif args[:2] == ["logcat", "-d"]:
    if "-b" in args:
        print("FAKE_CRASH_DIAGNOSTICS")
    if get("stage"):
        print("M06_LIVE_CONSENT_DIALOG_VISIBLE")
    if get("denied-ok") and mode != "missing-marker":
        print("M06_LIVE_CONSENT_DENIED_VERIFIED")
    if get("restored-ok"):
        print("M06_LIVE_CONSENT_RESTORED_VERIFIED")
elif args[:3] == ["shell", "pm", "grant"]:
    if get("revoked"):
        event("regrant")
    put("grant", "true")
    put("samples", "0")
elif args[:3] == ["shell", "pm", "revoke"]:
    if args[-1].endswith("READ_MEDIA_IMAGES"):
        event("revoke")
        put("revoked")
        put("grant", "false")
        put("samples", "0")
elif args[:3] == ["shell", "am", "force-stop"]:
    if get("revoked"):
        put("stopped")
elif args[:2] == ["shell", "pidof"]:
    print("7687")
elif args[0] == "shell" and args[1].startswith("pidof "):
    if mode == "transport-error":
        sys.exit(1)
    n = int(get("samples", "0")) + 1
    put("samples", str(n))
    # Simulate a lingering process at samples 1 and 3: the barrier
    # must start its quiet count over, not count nonconsecutive samples.
    if n in (1, 3):
        print("7687")
elif args[:3] == ["shell", "dumpsys", "package"]:
    grant = get("grant", "true")
    if mode == "permission-stuck":
        grant = "true"
    print("    android.permission.READ_MEDIA_IMAGES: granted=" + grant + ", flags=[ USER_SET]")
    print("    android.permission.READ_MEDIA_VISUAL_USER_SELECTED: granted=false, flags=[]")
elif args[:3] == ["shell", "am", "instrument"]:
    phase = args[args.index("m06_live_consent_phase") + 1]
    event(phase)
    if phase == "stage":
        put("stage")
        for _ in range(500):
            if get("stopped"):
                sys.exit(1)
            time.sleep(.01)
        sys.exit(2)
    if int(get("samples", "0")) < 8:
        print("Started before process settled")
        sys.exit(1)
    if mode == "denied-crash" and phase == "denied":
        print("INSTRUMENTATION_RESULT: shortMsg=Process crashed.")
        # Some versions of adb return zero for this instrumentation failure.
        sys.exit(0)
    if mode == "restored-fails" and phase == "restored":
        print("FAILURES!!!")
        sys.exit(1)
    put(phase + "-ok")
    print("OK (1 test)")
else:
    print("Unrecognized fake adb command:", args, file=sys.stderr)
    sys.exit(2)
'''


class LiveConsentHarnessTest(unittest.TestCase):
    def run_mode(self, mode):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            adb = root / "adb"
            adb.write_text(ADB)
            adb.chmod(0o755)
            sleep = root / "sleep"
            sleep.write_text("#!/bin/sh\n/bin/sleep .02\n")
            sleep.chmod(0o755)
            env = dict(os.environ, FAKE_STATE=tmp, FAKE_MODE=mode,
                       PATH=tmp + os.pathsep + os.environ["PATH"])
            result = subprocess.run(
                ["bash", str(SCRIPT)], env=env,
                text=True, capture_output=True, timeout=25,
            )
            events = (root / "events").read_text().splitlines()
            return result.returncode, result.stdout + result.stderr, events

    def test_success_requires_consecutive_quiet_samples_and_both_phases(self):
        code, output, events = self.run_mode("ok")
        self.assertEqual(code, 0, output)
        self.assertEqual(events, ["stage", "revoke", "denied", "regrant", "restored"])
        for marker in ("QUIESCENT phase=denied", "QUIESCENT phase=restored",
                       "DENIED_VERIFIED", "RESTORED_VERIFIED", "REVOKE_PASS"):
            self.assertIn(marker, output)

    def assert_denied_failure(self, mode, expected_events):
        code, output, events = self.run_mode(mode)
        self.assertNotEqual(code, 0, output)
        self.assertEqual(events, expected_events)
        self.assertIn("FAKE_CRASH_DIAGNOSTICS", output)
        self.assertNotIn("REVOKE_PASS", output)

    def test_process_crash_is_not_retried_even_with_zero_adb_status(self):
        self.assert_denied_failure("denied-crash", ["stage", "revoke", "denied"])

    def test_junit_ok_without_assertion_marker_fails(self):
        self.assert_denied_failure("missing-marker", ["stage", "revoke", "denied"])

    def test_unsettled_permission_prevents_instrumentation(self):
        self.assert_denied_failure("permission-stuck", ["stage", "revoke"])

    def test_transport_error_does_not_count_as_no_process(self):
        self.assert_denied_failure("transport-error", ["stage", "revoke"])

    def test_restored_assertion_failure_is_not_retried(self):
        code, output, events = self.run_mode("restored-fails")
        self.assertNotEqual(code, 0, output)
        self.assertEqual(events, ["stage", "revoke", "denied", "regrant", "restored"])
        self.assertIn("FAKE_CRASH_DIAGNOSTICS", output)
        self.assertNotIn("REVOKE_PASS", output)


if __name__ == "__main__":
    unittest.main()
