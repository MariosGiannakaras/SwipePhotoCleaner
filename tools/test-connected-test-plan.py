#!/usr/bin/env python3
"""Ensure every test, metric and visual frame has exactly one connected owner."""
import ast
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from xml.etree import ElementTree as ET
from connected_test_plan import LANES, screen_shard, source_inventory, test_shard

TOOLS = Path(__file__).resolve().parent
SOURCES = TOOLS.parent / "app/src/androidTest/java"
METRIC = ("A05_PROVIDER_PASS fixtures=1 catalog_rows=1 scan_ms=1,2,3 "
          "thumbnail_12_ms=4,5 thumbnail_max_bytes=6 preview_ms=7 preview_bytes=8 "
          "pss_before_kb=9 pss_after_kb=10 jpeg_bytes=11 single_sha256_ms=12 verified_move_ms=13")

class ConnectedPlanTest(unittest.TestCase):
    def setUp(self):
        self.expected = source_inventory(SOURCES)
        node = ast.parse((TOOLS / "log-m07-device-screens.py").read_text())
        self.screens = next(ast.literal_eval(item.value) for item in node.body
                            if isinstance(item, ast.Assign) and
                            any(isinstance(t, ast.Name) and t.id == "SCREEN_IDS" for t in item.targets))

    def test_partition_and_cli(self):
        a, b = (test_shard(self.expected, lane) for lane in LANES)
        self.assertEqual(len(a), 39)
        self.assertEqual(len(b), 31)
        self.assertFalse(a & b)
        self.assertEqual(a | b, self.expected)
        for lane, shard in zip(LANES, (a, b)):
            runner_filter = subprocess.check_output(
                [sys.executable, str(TOOLS / "connected_test_plan.py"), lane, "--sources", str(SOURCES)],
                text=True).strip().split(",")
            self.assertEqual(len(runner_filter), len(shard))
            self.assertEqual(set(runner_filter), {f"{cls}#{method}" for cls, method in shard})
        with self.assertRaises(ValueError):
            test_shard(self.expected - {next(iter(a))}, LANES[0])

    def test_legacy_java_stage_is_recognized_but_excluded(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "NormalTest.kt").write_text("package sample\n@Test fun normal() {}\n")
            legacy = root / "ReleaseUpgradeLegacyStageTest.java"
            legacy.write_text("package com.marios.swipephotocleaner.data;\n@Test\npublic void stageLegacyPairAndPendingPhoto() {}\n")
            self.assertEqual(source_inventory(root), {("sample.NormalTest", "normal")})
            (root / "ExtraTest.java").write_text("package sample;\n@Test public void extra() {}\n")
            self.assertIn(("sample.ExtraTest", "extra"), source_inventory(root))
            legacy.write_text("package com.marios.swipephotocleaner.data;\n@Test\nprivate void invalid() {}\n")
            with self.assertRaises(ValueError):
                source_inventory(root)

    def test_screen_partition(self):
        a, b = (set(screen_shard(self.screens, lane)) for lane in LANES)
        self.assertEqual(len(a), 83)
        self.assertEqual(len(b), 56)
        self.assertIn("sort-svg-preview", b)
        self.assertFalse(a & b)
        self.assertEqual(a | b, set(self.screens))
        self.assertTrue({"sort-video-filter", "sort-video-preview", "sort-video-completed", "sort-all-media-filter"} <= a)
        self.assertTrue({"review-scrolled-return", "sort-classified-empty", "sort-deferred-empty", "preview-correction-context", "preview-correction-neighbor"} <= a)
        self.assertTrue({"home-single", "editor-single", "date-month-picker", "date-range-picker"} <= a)
        self.assertIn("review-expanded-selected", b)
        self.assertIn("similarity-difference-registered", b)
        self.assertTrue({"similarity-compare-a", "similarity-compare-b", "similarity-compare-multiple", "similarity-compare-from-results", "gallery-compare-selection", "gallery-compare-b", "gallery-compare-correction", "gallery-compare-excluded", "gallery-compare-split", "review-filter-editor"} <= b)
        with self.assertRaises(ValueError):
            screen_shard(self.screens[:-1], LANES[0])
        with self.assertRaises(ValueError):
            screen_shard(self.screens[:-1] + (self.screens[0],), LANES[0])

    def test_connected_crash_diagnostics_preserve_original_outcome(self):
        # Use synthetic subprocesses, never the real emulator or Gradle. The
        # failure-enrichment path must not retry instrumentation or convert a
        # crash/timeout into success when diagnostic transport itself fails.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            commands = {
                "gradle": '''#!/bin/bash
echo run >> "$FAKE_STATE/invocations"
for i in {1..100}; do
    [[ -f "$FAKE_STATE/trace-ready" ]] && exit "$FAKE_RESULT"
    sleep .02
done
exit 99
''',
                "adb": '''#!/bin/bash
case "$*" in
  *"logcat -v brief -s"*)
    echo "I/SPC_SIMILARITY: gallery_correction_saved"
    echo "I/SPC_M07_GESTURE: held first move"
    echo "I/SPC_BATCH_NOTIFICATION: terminal status=completed checked=20 verified=20 total=20"
    echo "E/NotificationService: Package enqueue rate; Shedding com.marios.swipephotocleaner"
    for i in {1..165}; do echo "irrelevant synthetic vendor noise"; done
    touch "$FAKE_STATE/trace-ready"
    exec sleep 60 ;;
  *"logcat -b crash"*) echo "synthetic crash buffer"; exit 1 ;;
  *"exit-info"*) echo "synthetic exit info" ;;
  *"logcat -b events"*) echo "am_crash com.marios.swipephotocleaner" ;;
  *"devices -l"*) echo "synthetic emulator" ;;
  *) exit 1 ;;
esac
''',
                "sudo": "#!/bin/bash\nexit 1\n",
                "python3": '''#!/bin/bash
if [[ "$1" == "tools/log-m07-device-screens.py" ]]; then
    echo "synthetic screenshot transport failed"
    exit 1
fi
exec "$FAKE_PYTHON" "$@"
''',
            }
            for name, script in commands.items():
                path = root / name
                path.write_text(script)
                path.chmod(0o755)
            for exit_code in (0, 1, 124):
                with self.subTest(exit_code=exit_code):
                    (root / "trace-ready").unlink(missing_ok=True)
                    (root / "invocations").unlink(missing_ok=True)
                    result = subprocess.run(
                        ["bash", "tools/run-m07-connected.sh", "connected-extra"],
                        cwd=TOOLS.parent, text=True, capture_output=True, timeout=15,
                        env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                                 FAKE_PYTHON=sys.executable, FAKE_STATE=str(root),
                                 FAKE_RESULT=str(exit_code), RUNNER_TEMP=str(root)))
                    self.assertEqual(result.returncode, exit_code, result.stdout + result.stderr)
                    self.assertEqual((root / "invocations").read_text().splitlines(), ["run"])
                    gesture = result.stdout.split("M07_GESTURE_PHASE_TRACE_BEGIN", 1)[1].split("M07_GESTURE_PHASE_TRACE_END", 1)[0]
                    self.assertIn("held first move", gesture)
                    self.assertNotIn("vendor noise", gesture)
                    self.assertIn("M07_SIMILARITY_PHASE_TRACE_BEGIN", result.stdout)
                    self.assertIn("gallery_correction_saved", result.stdout)
                    self.assertIn("M07_SIMILARITY_PHASE_TRACE_END", result.stdout)
                    notification = result.stdout.split("M07_BATCH_NOTIFICATION_TRACE_BEGIN", 1)[1].split(
                        "M07_BATCH_NOTIFICATION_TRACE_END", 1)[0]
                    self.assertIn("terminal status=completed", notification)
                    self.assertIn("Shedding com.marios.swipephotocleaner", notification)
                    self.assertNotIn("vendor noise", notification)
                    for marker in ("M07_ANDROID_CRASH_BUFFER_BEGIN", "synthetic crash buffer",
                                   "synthetic exit info", "am_crash com.marios.swipephotocleaner",
                                   "synthetic screenshot transport failed"):
                        self.assertEqual(marker in result.stdout, exit_code != 0, marker)

    def test_revocation_failure_never_regrants_or_retries(self):
        # No Android, no media, no Pillow needed: use fake commands and assert
        # a failed diagnostic transport cannot turn a denied-phase failure
        # into success or allow a later mutation of the fixture.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            scripts = {
                "adb": '''#!/bin/bash
echo "$*" >> "$CALLS"
case "$*" in
  *"pidof "*) echo 1234;;
  *"m06_revoke_phase denied "*) if [[ "$FAIL_DENIED" == 1 ]]; then echo "FAILURES!!!"; else echo "OK (1 test)"; fi;;
  *"m06_revoke_phase "*) echo "OK (1 test)";;
esac
''',
                "python3": "#!/bin/bash\necho synthetic diagnostic unavailable\nexit 1\n",
            }
            for name, script in scripts.items():
                target = root / name
                target.write_text(script)
                target.chmod(0o755)
            for fail in (False, True):
                with self.subTest(fail=fail):
                    trace = root / f"calls-{fail}"
                    result = subprocess.run(
                        ["bash", "tools/verify-m06-permission-revocation.sh"],
                        cwd=TOOLS.parent, capture_output=True, text=True, timeout=15,
                        env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                                 CALLS=str(trace), FAIL_DENIED=str(int(fail))))
                    calls = trace.read_text()
                    self.assertEqual(result.returncode, int(fail), result.stdout + result.stderr)
                    self.assertEqual(calls.count("m06_revoke_phase stage "), 1)
                    self.assertEqual(calls.count("m06_revoke_phase denied "), 1)
                    self.assertEqual(calls.count("m06_revoke_phase restored "), 0 if fail else 1)
                    self.assertEqual(calls.count(
                        "pm grant com.marios.swipephotocleaner android.permission.READ_MEDIA_IMAGES"),
                        1 if fail else 2)
                    self.assertEqual("synthetic diagnostic unavailable" in result.stdout, fail)

    def test_xml_cannot_pass_with_wrong_shard_or_missing_performance(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            report = root / "TEST-synthetic.xml"
            ledger = root / "stages.txt"
            ledger.write_text("boot:START\nboot:PASS\nconnected:START\nconnected:PASS\nscreenshots:START\nscreenshots:PASS\n")
            trace = root / "trace.txt"
            output = root / "output"
            def summary(lane, cases, metric, expected_code):
                xml = ET.Element("testsuite", tests=str(len(cases)), failures="0", errors="0", skipped="0")
                for cls, method in cases:
                    ET.SubElement(xml, "testcase", classname=cls, name=method)
                ET.ElementTree(xml).write(report)
                trace.write_text(metric)
                output.unlink(missing_ok=True)
                result = subprocess.run([
                    sys.executable, str(TOOLS / "summarize-ci-evidence.py"), "android",
                    "--lane", "connected", "--shard", lane, "--expected-tests", str(len(test_shard(self.expected, lane))),
                    "--sources", str(SOURCES), "--reports", directory, "--trace", str(trace),
                    "--stages", str(ledger), "--output", str(output)], text=True, capture_output=True)
                self.assertEqual(result.returncode, expected_code, result.stdout + result.stderr)
                return output.read_text()
            a, b = (sorted(test_shard(self.expected, lane)) for lane in LANES)
            self.assertIn("A05=PASS A09=PASS A10=PASS", summary(LANES[0], a, METRIC, 0))
            self.assertIn("expected=31 actual=31 missing=0 unexpected=0 duplicates=0",
                          summary(LANES[1], b, "", 0))
            self.assertIn("missing=39 unexpected=31", summary(LANES[0], b, METRIC, 1))
            self.assertIn("duplicates=1", summary(LANES[1], b[1:] + [b[1]], "", 1))
            self.assertIn("MISSING_OR_AMBIGUOUS", summary(LANES[0], a, "", 1))

if __name__ == "__main__":
    unittest.main()
