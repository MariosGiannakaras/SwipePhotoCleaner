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
        a, b, c = (test_shard(self.expected, lane) for lane in LANES)
        self.assertEqual(len(a), 42)
        self.assertEqual(len(b), 31)
        self.assertEqual(len(c), 1)
        self.assertFalse(a & b or a & c or b & c)
        self.assertEqual(a | b | c, self.expected)
        # Home ownership diagnostics are native evidence only; they must
        # never alter the official capture inventory or extra-lane ownership.
        node = ast.parse((TOOLS / "log-m07-device-screens.py").read_text())
        diagnostics = next(ast.literal_eval(item.value) for item in node.body
                           if isinstance(item, ast.Assign) and
                           any(isinstance(t, ast.Name) and t.id == "diagnostic_frames" for t in item.targets))
        home = {"home-initial", "home-awaiting", "home-armed"}
        self.assertTrue(home <= set(diagnostics["connected"]))
        self.assertFalse(home & set(diagnostics["connected-extra"]))
        self.assertFalse(home & set(self.screens))
        for lane, shard in zip(LANES, (a, b, c)):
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

    def test_retired_swipe_search_is_absence_only(self):
        # A product route removal is not a reduction in native coverage:
        # only the shared negative assertion may reference the retired tag.
        references = []
        for source in sorted(SOURCES.rglob("*.kt")):
            references.extend((source.name, line.strip())
                              for line in source.read_text().splitlines()
                              if 'sortSimilarPhotos' in line)
        self.assertEqual(references, [("UnifiedCompareNativeSupport.kt",
                         'assertFalse(device.hasObject(By.res("sortSimilarPhotos")))')])

    def test_screen_partition(self):
        a, b, c = (set(screen_shard(self.screens, lane)) for lane in LANES)
        self.assertFalse(c)
        self.assertEqual(len(a), 107)
        self.assertIn("settings-all-files-access", a)
        self.assertTrue({
            "appearance-sort-date-menu-light",
            "appearance-sort-media-menu-light",
            "appearance-sort-options-light",
            "appearance-sort-order-menu-light",
            "appearance-sort-browse-light",
            "appearance-sort-date-menu-dark",
            "appearance-sort-media-menu-dark",
            "appearance-sort-options-dark",
            "appearance-sort-order-menu-dark",
            "appearance-sort-browse-dark",
        } <= a)
        self.assertTrue({"sort-position-options", "sort-browse-album", "sort-live-new-card",
                         "review-move-stopping", "review-move-stopped"} <= a)
        self.assertTrue({"configuration-import-review", "review-confirmation-blocked"} <= a)
        self.assertEqual(len(b), 83)
        self.assertTrue({"comparison-tools-exact", "comparison-tools-burst", "comparison-progress-held", "comparison-group-actions", "date-repair-incomplete-reasons"} <= b)
        self.assertTrue({"date-repair-scope-light", "date-repair-correction-light", "date-repair-sources-light", "date-repair-review-light", "date-repair-correction-dark", "date-repair-empty-light", "date-repair-empty-large-light", "date-repair-correction-large-light", "date-repair-correction-large-dark", "date-repair-empty-large-dark"} <= b)
        self.assertIn("sort-svg-preview", b)
        self.assertTrue({"background-trash-progress", "background-trash-result"} <= a)
        self.assertFalse(a & b)
        self.assertEqual(a | b, set(self.screens))
        self.assertTrue({"sort-video-filter", "sort-video-preview", "sort-video-completed", "sort-all-media-filter"} <= a)
        self.assertTrue({"review-scrolled-return", "sort-classified-empty", "sort-deferred-empty", "preview-correction-context", "preview-correction-neighbor"} <= a)
        self.assertTrue({"home-single", "editor-single", "date-month-picker", "date-range-picker"} <= a)
        self.assertIn("review-expanded-selected", b)
        self.assertTrue({"review-destination-groups", "review-destination-filtered", "sort-group-unavailable"} <= b)
        self.assertTrue({"operation-history-list", "operation-history-expanded"} <= a)
        self.assertTrue({"sort-burst-card", "similarity-burst-results", "similarity-duplicate-folders", "similarity-duplicate-choice", "similarity-duplicate-files", "similarity-duplicate-priority", "gallery-duplicates-results", "gallery-duplicates-rescan-menu", "gallery-duplicates-source-albums"} <= b)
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
        # Run the actual XML verifier against isolated synthetic reports,
        # not a mocked verifier or the checkout's real build outputs.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            workspace = root / "workspace"
            workspace.mkdir()
            (workspace / "tools").symlink_to(TOOLS, target_is_directory=True)
            source_link = workspace / "app/src/androidTest/java"
            source_link.parent.mkdir(parents=True)
            source_link.symlink_to(SOURCES, target_is_directory=True)
            report = workspace / "app/build/outputs/androidTest-results/connected/TEST-synthetic.xml"
            report.parent.mkdir(parents=True)
            fixture = root / "fixture.xml"
            # Fixture for the strict ordinary connected owned repair trace.
            # Synthetic data only; the same real parser must reject missing
            # or inconsistent markers even when the XML inventory passes.
            import runpy
            repair_fixture = runpy.run_path(str(TOOLS / "test-d24-owned-trace.py"))
            (root / "repair-trace").write_text(repair_fixture["trace"](
                repair_fixture["D"] + repair_fixture["BC"]) + "\n")
            (root / "repair-trace-wrong-inventory").write_text(repair_fixture["trace"](
                repair_fixture["D"] + repair_fixture["B"]) + "\n")
            commands = {
                "gradle": '''#!/bin/bash
echo run >> "$FAKE_STATE/invocations"
for i in {1..100}; do
    if [[ -f "$FAKE_STATE/trace-ready" ]]; then
        if [[ "$FAKE_RESULT" == "0" && -f "$FAKE_STATE/fixture.xml" ]]; then
            cp "$FAKE_STATE/fixture.xml" "$FAKE_REPORT" || exit 98
        fi
        exit "$FAKE_RESULT"
    fi
    sleep .02
done
exit 99
''',
                "adb": '''#!/bin/bash
case "$*" in
  *"logcat -v brief -s"*)
    echo "I/SPC_SIMILARITY: gallery_correction_saved"
    echo "I/SPC_M07_GESTURE: held first move"
    echo "I/SPC_AUDIT_A11Y: D26_SPC09_SWITCH observed"
    echo "I/SPC_AUDIT_A11Y: D26_SPC10_CALENDAR observed"
    if [[ "${FAKE_A11Y_TRACE:-valid}" != missing ]]; then
        echo "I/SPC_AUDIT_A11Y: AUDIT_PAIR_FOCUS observed"
    fi
    if [[ "${FAKE_A11Y_TRACE:-valid}" == duplicate ]]; then
        echo "I/SPC_AUDIT_A11Y: D26_SPC10_CALENDAR observed"
    fi
    echo "I/SPC_AUDIT_A11Y: AUDIT_BATCH_STATUS_OBSERVED synthetic"
    echo "I/SPC_AUDIT_A11Y: AUDIT_REVIEW_ROTATION_PASS synthetic"
    if [[ "${FAKE_A11Y_TRACE:-valid}" != missing-predictive ]]; then
        echo "I/SPC_AUDIT_A11Y: AUDIT_PREDICTIVE_BACK_OBSERVED synthetic"
    fi
    if [[ "${FAKE_A11Y_TRACE:-valid}" == duplicate-predictive ]]; then
        echo "I/SPC_AUDIT_A11Y: AUDIT_PREDICTIVE_BACK_OBSERVED synthetic"
    fi
    echo "I/SPC_A05_PERF: AUDIT_RESOURCE_CYCLES_PASS synthetic"
    if [[ "${FAKE_RESOURCE_TRACE:-valid}" != missing ]]; then
        echo "I/SPC_A05_PERF: AUDIT_VIDEO_CYCLES_PASS synthetic"
    fi
    if [[ "${FAKE_RESOURCE_TRACE:-valid}" == duplicate ]]; then
        echo "I/SPC_A05_PERF: AUDIT_RESOURCE_CYCLES_PASS synthetic"
    fi
    echo "I/SPC_BATCH_NOTIFICATION: terminal status=completed checked=20 verified=20 total=20"
    echo "E/NotificationService: Package enqueue rate; Shedding com.marios.swipephotocleaner"
    case "${FAKE_REPAIR_TRACE:-valid}" in
      valid) cat "$FAKE_STATE/repair-trace" ;;
      wrong-inventory) cat "$FAKE_STATE/repair-trace-wrong-inventory" ;;
    esac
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
if [[ "$1" == "tools/verify-swipe-motion.py" ]]; then
    touch "$4/ready"
    if [[ "$FAKE_WATCHER_RESULT" == "0" ]]; then
        echo "SWIPE_HOST_BOTH_DIRECTIONS_PASS"
    else
        echo "synthetic recording failure"
    fi
    exit "$FAKE_WATCHER_RESULT"
fi
if [[ "$1" == "tools/log-m07-device-screens.py" ]]; then
    echo "synthetic screenshot transport failed"
    exit 1
fi
if [[ "$1" == "tools/check-emulator-display.py" ]]; then
    echo "synthetic display diagnostic unavailable"
    exit 1
fi
exec "$FAKE_PYTHON" "$@"
''',
            }
            for name, script in commands.items():
                path = root / name
                path.write_text(script)
                path.chmod(0o755)
            scenarios = (
                ("motion", 0, 0, "valid"),
                ("motion", 1, 0, "missing"),
                ("motion", 124, 0, "missing"),
                ("motion", 0, 1, "valid"),
                ("connected-extra", 1, 0, "missing"),
                ("connected", 0, 0, "valid"),
                ("connected", 0, 0, "missing-repair-trace"),
                ("connected", 0, 0, "wrong-repair-inventory"),
                ("connected", 0, 0, "missing-a11y-trace"),
                ("connected", 0, 0, "duplicate-a11y-trace"),
                ("connected", 0, 0, "missing-predictive-trace"),
                ("connected", 0, 0, "duplicate-predictive-trace"),
                ("connected", 0, 0, "missing-resource-trace"),
                ("connected", 0, 0, "duplicate-resource-trace"),
                ("connected-extra", 0, 0, "valid"),
                ("connected", 0, 0, "crash"),
                ("connected-extra", 0, 0, "missing"),
                ("motion", 0, 0, "wrong-shard"),
                ("connected-extra", 0, 0, "duplicate"),
                ("connected", 0, 0, "skipped"),
            )
            for lane, exit_code, watcher_result, report_mode in scenarios:
                with self.subTest(lane=lane, exit_code=exit_code, watcher_result=watcher_result,
                                  report_mode=report_mode):
                    (root / "trace-ready").unlink(missing_ok=True)
                    (root / "invocations").unlink(missing_ok=True)
                    report.unlink(missing_ok=True)
                    fixture.unlink(missing_ok=True)
                    if report_mode != "missing":
                        cases = sorted(test_shard(self.expected, lane))
                        if report_mode == "crash":
                            cases = [("android-test", "testRunFailed")]
                        elif report_mode == "wrong-shard":
                            cases = sorted(test_shard(self.expected, "connected-extra"))
                        elif report_mode == "duplicate":
                            cases[0] = cases[1]
                        xml = ET.Element("testsuite", tests=str(len(cases)),
                                         failures=str(int(report_mode == "crash")), errors="0",
                                         skipped=str(int(report_mode == "skipped")))
                        for index, (cls, method) in enumerate(cases):
                            node = ET.SubElement(xml, "testcase", classname=cls, name=method)
                            if report_mode == "crash":
                                ET.SubElement(node, "failure", message="Instrumentation run failed due to Process crashed.")
                            elif report_mode == "skipped" and index == 0:
                                ET.SubElement(node, "skipped")
                        ET.ElementTree(xml).write(fixture)
                    connected_result = exit_code or int(report_mode != "valid")
                    result = subprocess.run(
                        ["bash", "tools/run-m07-connected.sh", lane],
                        cwd=workspace, text=True, capture_output=True, timeout=15,
                        env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                                 FAKE_PYTHON=sys.executable, FAKE_STATE=str(root),
                                 FAKE_REPORT=str(report), FAKE_RESULT=str(exit_code),
                                 FAKE_WATCHER_RESULT=str(watcher_result), RUNNER_TEMP=str(root),
                                 FAKE_REPAIR_TRACE={"missing-repair-trace": "missing",
                                                    "wrong-repair-inventory": "wrong-inventory"}.get(report_mode, "valid"),
                                 FAKE_A11Y_TRACE={"missing-a11y-trace": "missing",
                                                  "duplicate-a11y-trace": "duplicate",
                                                  "missing-predictive-trace": "missing-predictive",
                                                  "duplicate-predictive-trace": "duplicate-predictive"}.get(report_mode, "valid"),
                                 FAKE_RESOURCE_TRACE={"missing-resource-trace": "missing",
                                                      "duplicate-resource-trace": "duplicate"}.get(report_mode, "valid")))
                    self.assertEqual(result.returncode, connected_result or watcher_result, result.stdout + result.stderr)
                    if exit_code == 0:
                        if report_mode == "valid":
                            count = len(test_shard(self.expected, lane))
                            self.assertIn(f"expected={count} actual={count} missing=0 unexpected=0 duplicates=0", result.stdout)
                            if lane == "connected":
                                self.assertIn("D24_OWNED_EVIDENCE_VERIFIED mode=both", result.stdout)
                        elif report_mode in ("missing-repair-trace", "wrong-repair-inventory"):
                            self.assertIn("D24_OWNED_EVIDENCE_REFUSED", result.stdout + result.stderr)
                        elif report_mode in ("missing-a11y-trace", "duplicate-a11y-trace",
                                             "missing-predictive-trace", "duplicate-predictive-trace"):
                            self.assertIn("AUDIT_ACCESSIBILITY_EVIDENCE_REFUSED", result.stdout)
                        elif report_mode in ("missing-resource-trace", "duplicate-resource-trace"):
                            self.assertIn("AUDIT_RESOURCE_EVIDENCE_REFUSED", result.stdout)
                        elif report_mode == "crash":
                            self.assertIn("android-test.testRunFailed", result.stdout)
                        elif report_mode == "missing":
                            self.assertIn("report_integrity: MISSING", result.stdout)
                        elif report_mode == "wrong-shard":
                            self.assertIn("missing=1 unexpected=31", result.stdout)
                        elif report_mode == "duplicate":
                            self.assertIn("duplicates=1", result.stdout)
                        elif report_mode == "skipped":
                            self.assertIn("skipped=1", result.stdout)
                    self.assertEqual("M07_REAL_RELEASE_PHYSICAL_DISPLAY_BEGIN" in result.stdout, lane == "motion")
                    self.assertEqual("SWIPE_HOST_BOTH_DIRECTIONS_PASS" in result.stdout, lane == "motion" and watcher_result == 0)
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
                    accessibility = result.stdout.split("AUDIT_ACCESSIBILITY_TRACE_BEGIN", 1)[1].split(
                        "AUDIT_ACCESSIBILITY_TRACE_END", 1)[0]
                    self.assertIn("D26_SPC09_SWITCH", accessibility)
                    self.assertIn("D26_SPC10_CALENDAR", accessibility)
                    self.assertNotIn("vendor noise", accessibility)
                    self.assertIn("AUDIT_BATCH_STATUS_OBSERVED", accessibility)
                    self.assertIn("AUDIT_REVIEW_ROTATION_PASS", accessibility)
                    self.assertEqual("AUDIT_PREDICTIVE_BACK_OBSERVED" in accessibility,
                                     report_mode != "missing-predictive-trace")
                    resource = result.stdout.split("AUDIT_RESOURCE_TRACE_BEGIN", 1)[1].split(
                        "AUDIT_RESOURCE_TRACE_END", 1)[0]
                    self.assertIn("AUDIT_RESOURCE_CYCLES_PASS", resource)
                    self.assertEqual("AUDIT_VIDEO_CYCLES_PASS" in resource,
                                     report_mode != "missing-resource-trace")
                    self.assertNotIn("vendor noise", resource)
                    self.assertEqual("AUDIT_ACCESSIBILITY_EVIDENCE_CAPTURED count=6" in result.stdout,
                                     lane == "connected" and exit_code == 0 and report_mode == "valid")
                    for marker in ("M07_ANDROID_CRASH_BUFFER_BEGIN", "synthetic crash buffer",
                                   "synthetic exit info", "am_crash com.marios.swipephotocleaner"):
                        self.assertEqual(marker in result.stdout, connected_result != 0, marker)
                    self.assertEqual("synthetic screenshot transport failed" in result.stdout,
                                     lane != "motion" and connected_result != 0)

    def test_revocation_failure_never_regrants_or_retries(self):
        # Synthetic commands only. Each original-access assertion must pass
        # before regrant, cleanup or the next mutation is allowed.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            scripts = {
                "adb": '''#!/bin/bash
echo "$*" >> "$CALLS"
case "$*" in
  *"pidof '"*) if [[ "$MODE" == stop-transport ]]; then exit 1; fi;;
  *"pidof "*) echo 1234;;
  *"m06_revoke_phase "*)
    joined="$*"; phase="${joined#*m06_revoke_phase }"; phase="${phase%% *}"
    if [[ "$MODE" == "$phase" ]]; then echo "FAILURES!!!"
    elif [[ "$MODE" == "$phase-false-ok" ]]; then printf '%s\\n' "OK (1 test)" "FAILURES!!!"
    else echo "OK (1 test)"; fi
    if [[ "$phase" == original_* ]]; then
      marker="M06_ORIGINAL_ACCESS_${phase^^}_PASS"
      if [[ "$MODE" != "$phase-missing" ]]; then echo "$marker" >> "$MARKERS"; fi
      if [[ "$MODE" == "$phase-duplicate" ]]; then echo "$marker" >> "$MARKERS"; fi
    fi;;
  "logcat -c") : > "$MARKERS";;
  "logcat -d "*) cat "$MARKERS";;
esac
''',
                "python3": "#!/bin/bash\necho synthetic diagnostic unavailable\nexit 1\n",
            }
            for name, script in scripts.items():
                target = root / name
                target.write_text(script)
                target.chmod(0o755)
            for mode in ("ok", "denied", "original_stage", "original_stage-missing",
                         "stop-transport", "original_denied", "original_denied-false-ok",
                         "original_denied-missing", "original_denied-duplicate",
                         "original_restored", "original_restored-missing"):
                with self.subTest(mode=mode):
                    trace = root / f"calls-{mode}"
                    result = subprocess.run(
                        ["bash", "tools/verify-m06-permission-revocation.sh"],
                        cwd=TOOLS.parent, capture_output=True, text=True, timeout=15,
                        env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                                 CALLS=str(trace), MODE=mode, MARKERS=str(root / f"markers-{mode}")))
                    calls = trace.read_text()
                    self.assertEqual(result.returncode == 0, mode == "ok", result.stdout + result.stderr)
                    self.assertEqual(calls.count("m06_revoke_phase stage "), 1)
                    self.assertEqual(calls.count("m06_revoke_phase denied "), 1)
                    self.assertEqual(calls.count("m06_revoke_phase restored "), int(mode != "denied"))
                    self.assertEqual(calls.count(
                        "pm grant com.marios.swipephotocleaner android.permission.READ_MEDIA_IMAGES"),
                        1 if mode == "denied" else 2)
                    self.assertEqual("synthetic diagnostic unavailable" in result.stdout, mode == "denied")
                    denied_reached = mode not in ("denied", "original_stage", "original_stage-missing", "stop-transport")
                    restored_reached = mode == "ok" or mode.startswith("original_restored")
                    self.assertEqual(calls.count("m06_revoke_phase original_stage "), int(mode != "denied"))
                    self.assertEqual(calls.count("m06_revoke_phase original_denied "), int(denied_reached))
                    self.assertEqual(calls.count("m06_revoke_phase original_restored "), int(restored_reached))
                    self.assertEqual(calls.count(
                        "pm grant com.marios.swipephotocleaner android.permission.ACCESS_MEDIA_LOCATION"),
                        int(mode != "denied") + int(restored_reached))
                    self.assertEqual("M06_ORIGINAL_ACCESS_REVOKE_REGRANT_VERIFIED" in result.stdout, mode == "ok")

    def test_motion_lane_independent_launch_and_calibration_preserve_gate(self):
        # All commands are synthetic; never install/erase an actual package.
        cases = {
            "pass": 0, "launch_fail": 42, "swipe_fail": 23, "calibration_fail": 19,
            "uninstall_fail": 17, "package_stuck": 1, "scale_mismatch": 1, "recorder_dirty": 1,
        }
        stages = (
            "verify-m06-force-stop.sh", "verify-m06-three-photo-restart.sh",
            "verify-m06-before-provider-update.sh", "verify-m06-selected-photos.sh",
            "verify-m06-permission-revocation.sh", "verify-m06-owned-path.sh",
            "verify-m06-live-consent-revocation.sh",
        )
        for mode, expected in cases.items():
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                (root / "tools").mkdir()
                (root / "tools/run-m07-emulator-lane.sh").write_text(
                    (TOOLS / "run-m07-emulator-lane.sh").read_text())
                for apk in (
                    "m06fixture/build/outputs/apk/debug/m06fixture-debug.apk",
                    "app/build/outputs/apk/debug/app-debug.apk",
                    "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
                ):
                    path = root / apk
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_text("synthetic marker, not APK")
                for stage in stages:
                    (root / "tools" / stage).write_text(
                        '#!/bin/bash\necho "$0" >> "$CALLS"\n'
                        'if [[ "$MODE" == revoke_fail && "$0" == *permission-revocation.sh ]]; then exit 23; fi\n')
                (root / "tools/run-m07-connected.sh").write_text(
                    '#!/bin/bash\necho "$0 $*" >> "$CALLS"\n'
                    'if [[ "$MODE" == swipe_fail ]]; then exit 23; fi\n')
                commands = {
                    "adb": '''#!/bin/bash
echo "adb $*" >> "$CALLS"
case "$*" in
  "shell getprop ro.build.version.sdk") echo 37;;
  "shell settings get global "*) if [[ "$MODE" == scale_mismatch && -f "$MARKER" ]]; then echo 1; else echo 0; fi;;
  "uninstall com.marios.swipephotocleaner") if [[ "$MODE" == uninstall_fail ]]; then exit 17; fi;;
  "shell pm list packages com.marios.swipephotocleaner")
    echo package:com.marios.swipephotocleaner.m06fixture
    if [[ "$MODE" == package_stuck ]]; then echo package:com.marios.swipephotocleaner; fi;;
  "shell dumpsys activity activities") echo com.marios.swipephotocleaner;;
esac
exit 0
''',
                    "python3": '''#!/bin/bash
echo "python3 $*" >> "$CALLS"
if [[ "$1" == tools/verify-swipe-motion.py && "$MODE" == calibration_fail ]]; then exit 19; fi
if [[ "$1" == tools/verify-launch-motion.py ]]; then
    touch "$MARKER"
    if [[ "$MODE" != recorder_dirty ]]; then touch "$SPC_LAUNCH_RECORDER_CLEAN"; fi
    if [[ "$MODE" == launch_fail ]]; then exit 42; fi
fi
exit 0
''',
                }
                for name, script in commands.items():
                    path = root / name
                    path.write_text(script)
                    path.chmod(0o755)
                trace = root / "calls"
                result = subprocess.run(
                    ["bash", "tools/run-m07-emulator-lane.sh", "motion"],
                    cwd=root, capture_output=True, text=True, timeout=15,
                    env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                             CALLS=str(trace), MODE=mode, MARKER=str(root / "launch-called"),
                             RUNNER_TEMP=str(root)))
                self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
                calls = trace.read_text().splitlines()
                launch = "python3 tools/verify-launch-motion.py"
                install = "adb install app/build/outputs/apk/debug/app-debug.apk"
                uninstall = "adb uninstall com.marios.swipephotocleaner"
                calibration = "python3 tools/verify-swipe-motion.py calibrate"
                swipe = "tools/run-m07-connected.sh motion"
                self.assertEqual(calls.count(calibration), 1)
                ledger = (root / "spc-emulator-stages.txt").read_text()
                if mode == "calibration_fail":
                    self.assertNotIn(install, calls)
                    self.assertNotIn("calibration:PASS", ledger)
                    continue
                self.assertEqual(calls.count(launch), 1)
                self.assertLess(calls.index(calibration), calls.index(install))
                self.assertLess(calls.index(install), calls.index(launch))
                self.assertLess(calls.index(launch), calls.index(uninstall))
                launch_ledger = (root / "spc-motion-launch-stages.txt").read_text()
                clean = mode in ("pass", "launch_fail", "swipe_fail")
                self.assertEqual("M07_INDEPENDENT_LAUNCH_CLEAN_BASELINE=PASS" in result.stdout, clean)
                self.assertEqual(calls.count(swipe), int(clean))
                if clean:
                    self.assertLess(calls.index(uninstall), calls.index(swipe))
                self.assertEqual("launch:PASS" in launch_ledger, mode in ("pass", "swipe_fail"))
                self.assertEqual("screenshots:PASS" in ledger, mode in ("pass", "launch_fail"))
                self.assertEqual("connected:PASS" in ledger, mode in ("pass", "launch_fail"))
                self.assertNotIn("force_stop:START", ledger)
                if mode == "launch_fail":
                    self.assertIn("Independent actual cold launch verification failed (42)", result.stdout)
                if mode == "pass":
                    # Recovery has no motion recording or test-only app install before mutations.
                    trace.unlink()
                    result = subprocess.run(
                        ["bash", "tools/run-m07-emulator-lane.sh", "recovery"], cwd=root,
                        capture_output=True, text=True, timeout=15,
                        env=dict(os.environ, PATH=str(root) + os.pathsep + os.environ["PATH"],
                                 CALLS=str(trace), MODE="pass", MARKER=str(root/"launch-called"),
                                 RUNNER_TEMP=str(root)))
                    self.assertEqual(result.returncode, 0, result.stdout+result.stderr)
                    calls = trace.read_text().splitlines()
                    self.assertNotIn(launch, calls)
                    self.assertNotIn(calibration, calls)
                    self.assertEqual(calls.count("tools/"+stages[0]), 1)
                    self.assertEqual(calls.count("tools/"+stages[-1]), 1)
                    self.assertEqual(calls.count("tools/verify-m06-owned-path.sh"), 1)
                    self.assertLess(calls.index("tools/verify-m06-permission-revocation.sh"),
                                    calls.index("tools/verify-m06-owned-path.sh"))
                    self.assertLess(calls.index("tools/verify-m06-owned-path.sh"),
                                    calls.index("tools/verify-m06-live-consent-revocation.sh"))
                    self.assertIn("screenshots:PASS", (root/"spc-emulator-stages.txt").read_text())

    def test_motion_launch_ledger_is_independent_and_fail_closed(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            ledger, output = root/"ledger", root/"out"
            for content, expected, status in (
                ("",1,"launch=NOT_RUN"),
                ("launch:START\n",1,"launch=INCOMPLETE"),
                ("launch:START\nlaunch:PASS\n",0,"launch=PASS"),
                ("launch:PASS\n",1,"INVALID_LEDGER"),
                ("launch:START\nlaunch:PASS\nlaunch:PASS\n",1,"INVALID_LEDGER"),
            ):
                ledger.write_text(content)
                output.unlink(missing_ok=True)
                result = subprocess.run([sys.executable,str(TOOLS/"summarize-ci-evidence.py"),"native",
                    "--stage-profile","motion-launch","--stages",str(ledger),"--output",str(output)],
                    capture_output=True,text=True)
                self.assertEqual(result.returncode,expected,result.stdout+result.stderr)
                self.assertIn(status,output.read_text())

    def test_xml_cannot_pass_with_wrong_shard_or_missing_performance(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            report = root / "TEST-synthetic.xml"
            ledger = root / "stages.txt"
            ordinary = "boot:START\nboot:PASS\nconnected:START\nconnected:PASS\nscreenshots:START\nscreenshots:PASS\n"
            motion = ordinary.replace("connected:START", "calibration:START\ncalibration:PASS\nconnected:START")
            trace = root / "trace.txt"
            output = root / "output"
            def summary(lane, cases, metric, expected_code, calibrated=True):
                ledger.write_text(motion if lane == "motion" and calibrated else ordinary)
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
            a, b, c = (sorted(test_shard(self.expected, lane)) for lane in LANES)
            self.assertIn("A05=PASS A09=PASS A10=PASS", summary(LANES[0], a, METRIC, 0))
            self.assertIn("expected=31 actual=31 missing=0 unexpected=0 duplicates=0",
                          summary(LANES[1], b, "", 0))
            self.assertIn("missing=42 unexpected=31", summary(LANES[0], b, METRIC, 1))
            self.assertIn("duplicates=1", summary(LANES[1], b[1:] + [b[1]], "", 1))
            self.assertIn("MISSING_OR_AMBIGUOUS", summary(LANES[0], a, "", 1))
            self.assertIn("expected=1 actual=1 missing=0 unexpected=0 duplicates=0", summary(LANES[2], c, "", 0))
            self.assertIn("INVALID_LEDGER", summary(LANES[2], c, "", 1, calibrated=False))
            self.assertIn("missing=1 unexpected=31", summary(LANES[2], b, "", 1))

if __name__ == "__main__":
    unittest.main()
