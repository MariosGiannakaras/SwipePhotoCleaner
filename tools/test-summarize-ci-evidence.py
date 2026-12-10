#!/usr/bin/env python3
"""Synthetic host-only regression tests for compact evidence (no device or APK)."""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET
from connected_test_plan import source_inventory

SCRIPT = Path(__file__).with_name("summarize-ci-evidence.py")
JVM_SOURCES = SCRIPT.resolve().parents[1] / "app/src/test/java"
# Independently pin the expected complete inventory, and derive all synthetic
# report assertions from this one test-side value. Workflows must match it.
JVM_TEST_COUNT = 218
FULL_JVM_INVENTORY = (f"expected={JVM_TEST_COUNT} actual={JVM_TEST_COUNT} "
                      "missing=0 unexpected=0 duplicates=0")
STAGES = ("boot", "connected", "force_stop", "three_photo", "pre_provider",
          "selected", "revoke", "live_revoke", "screenshots")
ANDROID_CASES = (
    ("MediaPerformanceDeviceTest", "boundedProviderScanThumbnailAndVerifiedMoveCosts"),
    ("RestoredPairRouteDeviceTest", "restoredPairRouteWaitsForMatchingRoomRowRatherThanMountingNullMode"),
    ("MediaStoreDeviceTest", "newPermissionRevisionClearsStaleGalleryButPreservesQueuedDecisions"),
)
JVM_CASES = (
    ("MediaOperationsRobolectricTest", "limitedReadAfterConsentRejectsMoveEvenWhenSourceIsReadable"),
    ("MediaOperationsRobolectricTest", "fullAccessLossAtDurableBoundaryReleasesJournalWithoutWrite"),
)
METRICS = ("A05_PROVIDER_PASS fixtures=1 catalog_rows=1 scan_ms=1,2,3 "
           "thumbnail_12_ms=4,5 thumbnail_max_bytes=6 preview_ms=7 preview_bytes=8 "
           "pss_before_kb=9 pss_after_kb=10 jpeg_bytes=11 single_sha256_ms=12 verified_move_ms=13")

class EvidenceTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.reports = self.root / "reports"
        self.reports.mkdir()
        self.trace = self.root / "trace"
        self.trace.write_text(METRICS)
        self.ledger = self.root / "stages"
        self.output = self.root / "output"
        self.events = [f"{stage}:{state}" for stage in STAGES for state in ("START", "PASS")]
        self.ledger.write_text("\n".join(self.events) + "\n")

    def report(self, mode, failed=0):
        cases = ANDROID_CASES if mode == "android" else JVM_CASES
        root = ET.Element("testsuite", tests=str(len(cases) + failed),
                          failures=str(failed), errors="0", skipped="0")
        for cls, method in cases:
            package = "com.marios.swipephotocleaner.data" if mode == "jvm" else "com.marios.swipephotocleaner"
            ET.SubElement(root, "testcase", classname=f"{package}.{cls}", name=method)
        for index in range(failed):
            case = ET.SubElement(root, "testcase",
                                 classname="com.marios.swipephotocleaner.ExampleDeviceTest",
                                 name=f"exampleFailure{index}")
            issue = ET.SubElement(case, "failure", type="java.lang.AssertionError",
                                  message="Never disclose arbitrary assertion messages")
            issue.text = ("java.lang.AssertionError: private-looking fixture string\n"
                          "\tat com.marios.swipephotocleaner.ExampleDeviceTest.example(ExampleDeviceTest.kt:123)")
        ET.ElementTree(root).write(self.reports / "TEST-synthetic.xml")

    def run_summary(self, mode, expected_code, extra=()):
        self.output.unlink(missing_ok=True)
        cmd = [sys.executable, str(SCRIPT), mode, "--reports", str(self.reports),
               "--output", str(self.output)]
        if mode == "jvm" and "--sources" not in extra:
            cmd += ["--sources", str(JVM_SOURCES), "--expected-tests", str(JVM_TEST_COUNT)]
        if mode == "android":
            cmd += ["--trace", str(self.trace), "--stages", str(self.ledger)]
        if mode == "native":
            cmd += ["--stages", str(self.ledger)]
        result = subprocess.run(cmd + list(extra), text=True, capture_output=True)
        self.assertEqual(result.returncode, expected_code, result.stdout + result.stderr)
        return dict(line.split("=", 1) for line in self.output.read_text().splitlines())

    def test_all_android_stages_pass(self):
        self.report("android")
        out = self.run_summary("android", 0)
        self.assertEqual(out["failure_1"], "NONE")
        self.assertEqual(out["stages"], " ".join(f"{stage}=PASS" for stage in STAGES))
        self.assertIn("fixtures=1", out["perf_decode"])

    def test_connected_failure_identified_without_message(self):
        self.report("android", failed=1)
        self.ledger.write_text("\n".join(self.events[:3]) + "\n")
        out = self.run_summary("android", 1)
        self.assertEqual(out["failure_1"], "ExampleDeviceTest.exampleFailure0 AssertionError ExampleDeviceTest.kt:123")
        self.assertEqual(out["failure_2"], "NONE")
        self.assertNotIn("private-looking", str(out))
        self.assertNotIn("Never disclose", str(out))
        self.assertIn("boot=PASS connected=INCOMPLETE force_stop=NOT_RUN", out["stages"])

    def test_native_failure_with_green_junit_is_not_a_pass(self):
        self.report("android")
        self.ledger.write_text("\n".join(self.events[:11]) + "\n")
        out = self.run_summary("android", 1)
        self.assertIn("pre_provider=PASS selected=INCOMPLETE revoke=NOT_RUN", out["stages"])

    def test_missing_reordered_or_duplicate_stages_fail_closed(self):
        self.report("android")
        for events in ([], self.events[1:], self.events + ["screenshots:PASS"]):
            with self.subTest(events=events):
                self.ledger.write_text("\n".join(events) + ("\n" if events else ""))
                out = self.run_summary("android", 1)
                self.assertTrue("INVALID_LEDGER" == out["stages"] or "boot=NOT_RUN" in out["stages"])
        self.ledger.unlink()
        self.assertIn("boot=NOT_RUN", self.run_summary("android", 1)["stages"])

    def test_connected_lane_requires_its_own_complete_ledger_and_count(self):
        self.report("android")
        stages = ("boot", "connected", "screenshots")
        self.ledger.write_text("\n".join(f"{s}:{state}" for s in stages for state in ("START", "PASS")) + "\n")
        out = self.run_summary("android", 0, ("--lane", "connected", "--expected-tests", "3"))
        self.assertEqual(out["stages"], "boot=PASS connected=PASS screenshots=PASS")
        self.run_summary("android", 1, ("--lane", "connected", "--expected-tests", "60"))
        self.run_summary("android", 1)
        self.ledger.write_text("boot:START\nboot:PASS\nconnected:START\nconnected:PASS\n")
        self.assertIn("screenshots=NOT_RUN", self.run_summary("android", 1, ("--lane", "connected"))["stages"])

    def test_native_lane_requires_all_recovery_stages_without_junit(self):
        stages = ("boot", "prepare", "force_stop", "three_photo", "pre_provider",
                  "selected", "revoke", "live_revoke", "screenshots")
        events = [f"{s}:{state}" for s in stages for state in ("START", "PASS")]
        self.ledger.write_text("\n".join(events) + "\n")
        self.assertEqual(self.run_summary("native", 0)["stages"], " ".join(f"{s}=PASS" for s in stages))
        for end in range(len(events)):
            self.ledger.write_text("\n".join(events[:end]) + ("\n" if end else ""))
            self.run_summary("native", 1)
        self.ledger.write_text("\n".join(self.events) + "\n")
        self.assertEqual(self.run_summary("native", 1)["stages"], "INVALID_LEDGER")

    def test_connected_inventory_rejects_missing_duplicate_and_replacement(self):
        self.report("android")
        sources = self.root / "sources"
        sources.mkdir()
        for cls, method in ANDROID_CASES:
            (sources / (cls + ".kt")).write_text(
                "package com.marios.swipephotocleaner\n@Test fun " + method + "() {}\n"
            )
        stages = ("boot", "connected", "screenshots")
        self.ledger.write_text("\n".join(f"{s}:{state}" for s in stages for state in ("START", "PASS")) + "\n")
        flags = ("--lane", "connected", "--sources", str(sources), "--expected-tests", "3")
        passed = self.run_summary("android", 0, flags)
        self.assertEqual(passed["inventory"], "expected=3 actual=3 missing=0 unexpected=0 duplicates=0")
        # Before screenshots/metrics exist, require the exact XML inventory.
        self.ledger.unlink()
        self.trace.unlink()
        early = self.run_summary("android", 0, flags + ("--reports-only",))
        self.assertEqual(early["inventory"], passed["inventory"])
        self.assertNotIn("stages", early)
        self.assertNotIn("perf_decode", early)
        self.run_summary("android", 1, flags)
        self.ledger.write_text("\n".join(f"{s}:{state}" for s in stages for state in ("START", "PASS")) + "\n")
        self.trace.write_text(METRICS)
        path = self.reports / "TEST-synthetic.xml"
        tree = ET.parse(path)
        root = tree.getroot()
        first, second = root.findall("testcase")[:2]
        # Preserve the XML count while replacing one required test with a duplicate.
        second.set("classname", first.get("classname"))
        second.set("name", first.get("name"))
        tree.write(path)
        out = self.run_summary("android", 1, flags)
        self.assertIn("missing=1", out["inventory"])
        self.assertIn("duplicates=1", out["inventory"])
        self.run_summary("android", 1, flags + ("--reports-only",))
        # Replace one case with an unknown name instead (same total).
        self.report("android")
        tree = ET.parse(path)
        tree.getroot().findall("testcase")[1].set("name", "unapprovedReplacement")
        tree.write(path)
        self.assertIn("unexpected=1", self.run_summary("android", 1, flags)["inventory"])
        self.run_summary("android", 1, flags + ("--reports-only",))
        # #232: Gradle returned success with a synthetic testRunFailed report.
        crashed = ET.Element("testsuite", tests="1", failures="1", errors="0", skipped="0")
        case = ET.SubElement(crashed, "testcase", classname="android-test", name="testRunFailed")
        ET.SubElement(case, "failure", message="Instrumentation run failed due to Process crashed.")
        ET.ElementTree(crashed).write(path)
        early = self.run_summary("android", 1, flags + ("--reports-only",))
        self.assertIn("missing=3 unexpected=1", early["inventory"])
        path.unlink()
        early = self.run_summary("android", 1, flags + ("--reports-only",))
        self.assertEqual(early["report_integrity"], "MISSING")

    def complete_jvm_report(self):
        expected = sorted(source_inventory(JVM_SOURCES, exclude_classes=()))
        self.assertEqual(len(expected), JVM_TEST_COUNT)
        root = ET.Element("testsuite", tests=str(len(expected)),
                          failures="0", errors="0", skipped="0")
        for cls, method in expected:
            ET.SubElement(root, "testcase", classname=cls, name=method)
        path = self.reports / "TEST-full-jvm.xml"
        ET.ElementTree(root).write(path)
        return path

    def test_jvm_gate_rejects_only_two_audit_tests(self):
        self.report("jvm")
        out = self.run_summary("jvm", 1)
        self.assertIn("tests=2", out["counts"])
        self.assertIn(f"missing={JVM_TEST_COUNT - len(JVM_CASES)}", out["inventory"])
        self.assertEqual(out["report_integrity"], "PASS")

    def test_jvm_exact_inventory_accepts_complete_report_and_rejects_omissions_or_replacements(self):
        path = self.complete_jvm_report()
        out = self.run_summary("jvm", 0)
        self.assertEqual(out["inventory"], FULL_JVM_INVENTORY)
        self.assertEqual(out["report_integrity"], "PASS")

        for scenario in ("missing", "duplicate", "replacement"):
            with self.subTest(scenario=scenario):
                self.complete_jvm_report()
                tree = ET.parse(path)
                root = tree.getroot()
                first, second = root.findall("testcase")[:2]
                if scenario == "missing":
                    root.remove(second)
                    root.set("tests", str(JVM_TEST_COUNT - 1))
                elif scenario == "duplicate":
                    second.attrib.update(first.attrib)
                else:
                    second.set("name", "unapprovedReplacement")
                tree.write(path)
                out = self.run_summary("jvm", 1)
                self.assertIn("missing=1", out["inventory"])
                if scenario == "duplicate":
                    self.assertIn("duplicates=1", out["inventory"])
                if scenario == "replacement":
                    self.assertIn("unexpected=1", out["inventory"])

    def test_jvm_gate_rejects_misleading_aggregate_and_child_failure_or_skip(self):
        path = self.complete_jvm_report()
        for tag in ("failure", "error", "skipped"):
            with self.subTest(tag=tag):
                self.complete_jvm_report()
                tree = ET.parse(path)
                ET.SubElement(tree.getroot().find("testcase"), tag)
                tree.write(path)  # Aggregate false green: full count, no issues.
                result = self.run_summary("jvm", 1)
                self.assertIn("failures=0 errors=0 skipped=0", result["counts"])
                self.assertEqual(result["report_integrity"], "MISMATCH")
                self.assertEqual(result["inventory"], FULL_JVM_INVENTORY)
        self.complete_jvm_report()
        tree = ET.parse(path)
        tree.getroot().remove(tree.getroot().find("testcase"))
        tree.write(path)  # One case missing from the declared full count.
        self.assertIn(f"actual={JVM_TEST_COUNT - 1}", self.run_summary("jvm", 1)["inventory"])

    def test_jvm_workflows_require_exact_inventory(self):
        for name in ("screenshots.yml", "build-apk.yml"):
            source = (SCRIPT.resolve().parents[1] / ".github/workflows" / name).read_text()
            self.assertIn(f"summarize-ci-evidence.py jvm --sources app/src/test/java --expected-tests {JVM_TEST_COUNT}", source)
            self.assertIn("python3 tools/test-summarize-ci-evidence.py", source)

    def test_jvm_cannot_run_without_mandatory_source_and_count(self):
        self.report("jvm")
        args = [sys.executable, str(SCRIPT), "jvm", "--reports", str(self.reports),
                "--output", str(self.output)]
        for flags in ([], ["--sources", str(JVM_SOURCES)], ["--expected-tests", str(JVM_TEST_COUNT)]):
            result = subprocess.run(args + flags, capture_output=True, text=True)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("JVM evidence requires exact source inventory and expected test count", result.stderr)

    def test_more_failure_details_bounded_in_jvm(self):
        self.report("jvm", failed=3)
        out = self.run_summary("jvm", 1)
        self.assertIn("exampleFailure0", out["failure_1"])
        self.assertIn("exampleFailure1", out["failure_2"])
        self.assertEqual(out["additional_failures"], "1")
        self.assertNotIn("stages", out)

    def test_missing_metrics_still_fails(self):
        self.report("android")
        self.trace.unlink()
        self.assertEqual(self.run_summary("android", 1)["perf_decode"], "MISSING_OR_AMBIGUOUS")

if __name__ == "__main__":
    unittest.main()
