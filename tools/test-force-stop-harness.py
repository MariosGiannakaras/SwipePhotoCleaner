#!/usr/bin/env python3
"""Verify force-stop instrumentation failures stay fatal and retain diagnostics."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("verify-m06-force-stop.sh").resolve()
ADB = r'''#!/usr/bin/env python3
import os
from pathlib import Path
import sys

state = Path(os.environ["FAKE_STATE"])
args = sys.argv[1:]
mode = os.environ["FAKE_MODE"]
with (state / "events").open("a") as out:
    out.write(" ".join(args) + "\n")

if args[0] == "install" or args[:3] == ["shell", "pm", "grant"]:
    pass
elif args[:3] == ["shell", "am", "instrument"]:
    phase = args[args.index("m06_force_stop_phase") + 1]
    if phase == "stage" and mode in ("crash-zero", "crash-nonzero", "no-transport"):
        print("INSTRUMENTATION_RESULT: shortMsg=Process crashed.")
        sys.exit(7 if mode == "crash-nonzero" else 0)
    if phase == "verify" and mode == "verify-error":
        print("FAILURES!!!")
        sys.exit(1)
    print("OK (1 test)")
elif args[:3] == ["shell", "pm", "revoke"]:
    pass
elif args[:3] == ["shell", "am", "start"]:
    (state / "pid").write_text("222" if (state / "killed").exists() else "111")
elif args[:2] == ["shell", "pidof"]:
    pid = state / "pid"
    if pid.exists():
        print(pid.read_text())
elif args[:3] == ["shell", "am", "force-stop"]:
    (state / "pid").unlink(missing_ok=True)
    (state / "killed").touch()
elif args[:2] == ["logcat", "-d"]:
    if mode == "no-transport":
        sys.exit(1)
    if "events" in args:
        print("am_proc_died: com.marios.swipephotocleaner")
    else:
        print("FAKE_CRASH_DIAGNOSTICS" if "crash" in args else "FAKE_RUNTIME_DIAGNOSTICS")
elif args[:4] == ["shell", "dumpsys", "activity", "exit-info"]:
    if mode == "no-transport":
        sys.exit(1)
    print("FAKE_EXIT_INFO " + args[4])
else:
    sys.exit(9)
'''

class ForceStopHarnessTest(unittest.TestCase):
    def run_mode(self, mode):
        with tempfile.TemporaryDirectory() as tmp:
            adb = Path(tmp) / "adb"
            adb.write_text(ADB)
            adb.chmod(0o755)
            result = subprocess.run(
                ["bash", str(SCRIPT)], text=True, capture_output=True,
                env=dict(os.environ, FAKE_STATE=tmp, FAKE_MODE=mode,
                         PATH=tmp + os.pathsep + os.environ["PATH"]), timeout=15,
            )
            events = (Path(tmp) / "events").read_text().splitlines()
            return result.returncode, result.stdout + result.stderr, events

    def test_success_requires_both_instrumentation_phases_and_actual_pid_transition(self):
        code, output, events = self.run_mode("ok")
        self.assertEqual(code, 0, output)
        self.assertIn("M06_FORCESTOP_CONFIRMED old_pid=111", output)
        self.assertIn("M06_FORCESTOP_RELAUNCHED pid=222", output)
        self.assertIn("M06_FORCESTOP_RECOVERY_VERIFIED", output)
        self.assertEqual(sum("am instrument" in e for e in events), 2)
        self.assertFalse(any(e.startswith("logcat") for e in events))

    def assert_stage_failure(self, mode, expected_code):
        code, output, events = self.run_mode(mode)
        self.assertEqual(code, expected_code, output)
        self.assertIn("M06 force-stop failure diagnostics", output)
        self.assertEqual(sum("am instrument" in e for e in events), 1)
        self.assertFalse(any("am force-stop" in e for e in events))
        self.assertEqual(sum(e.startswith("logcat -d") for e in events), 3)
        self.assertEqual(sum(e.startswith("shell dumpsys activity exit-info") for e in events), 2)
        runtime = next(e for e in events if "ActivityManager:I" in e)
        self.assertNotIn("-t ", runtime)
        self.assertIn("-b main -b system", runtime)
        self.assertNotIn("M06_FORCESTOP_RECOVERY_VERIFIED", output)
        return output

    def test_zero_status_without_junit_ok_still_fails_and_dumps_crash(self):
        output = self.assert_stage_failure("crash-zero", 1)
        self.assertIn("FAKE_CRASH_DIAGNOSTICS", output)
        self.assertIn("FAKE_RUNTIME_DIAGNOSTICS", output)
        self.assertIn("FAKE_EXIT_INFO com.marios.swipephotocleaner", output)
        self.assertIn("am_proc_died: com.marios.swipephotocleaner", output)

    def test_nonzero_instrumentation_status_preserved(self):
        self.assert_stage_failure("crash-nonzero", 7)

    def test_diagnostics_transport_failure_does_not_mask_original_failure(self):
        self.assert_stage_failure("no-transport", 1)

    def test_pre_provider_crash_preserves_diagnostics_and_single_mutation_attempt(self):
        script = SCRIPT.with_name("verify-m06-before-provider-update.sh")
        fake = ADB.replace('phase = args[args.index("m06_force_stop_phase") + 1]',
                           'phase = args[args.index("m06_pre_provider_phase") + 1]')
        fake = fake.replace('elif args[:2] == ["logcat", "-d"]:', '''elif args[:2] == ["logcat", "-c"]:
    pass
elif args[:2] == ["logcat", "-d"]:''')
        with tempfile.TemporaryDirectory() as tmp:
            adb = Path(tmp) / "adb"
            adb.write_text(fake)
            adb.chmod(0o755)
            result = subprocess.run(
                ["bash", str(script)], text=True, capture_output=True,
                env=dict(os.environ, FAKE_STATE=tmp, FAKE_MODE="crash-zero",
                         PATH=tmp + os.pathsep + os.environ["PATH"]), timeout=15,
            )
            events = (Path(tmp) / "events").read_text().splitlines()
            output = result.stdout + result.stderr
            self.assertEqual(result.returncode, 1, output)
            self.assertIn("M06 pre-provider failure diagnostics", output)
            self.assertIn("Process crashed.", output)
            self.assertIn("FAKE_CRASH_DIAGNOSTICS", output)
            self.assertIn("FAKE_EXIT_INFO com.marios.swipephotocleaner", output)
            self.assertEqual(sum("am instrument" in e for e in events), 1)
            self.assertNotIn("M06_PRE_PROVIDER_KILL_RECOVERY_VERIFIED", output)
            self.assertFalse(any("am start" in e for e in events))

    def test_verify_failure_is_not_retried_or_marked_pass(self):
        code, output, events = self.run_mode("verify-error")
        self.assertEqual(code, 1, output)
        self.assertEqual(sum("am instrument" in e for e in events), 2)
        self.assertIn("FAKE_CRASH_DIAGNOSTICS", output)
        self.assertNotIn("M06_FORCESTOP_RECOVERY_VERIFIED", output)

if __name__ == "__main__":
    unittest.main()
