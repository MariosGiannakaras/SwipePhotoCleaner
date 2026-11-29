#!/usr/bin/env python3
"""Ensure every test, metric and visual frame has exactly one connected owner."""
import ast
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
        self.assertEqual(len(a), 34)
        self.assertEqual(len(b), 30)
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
        self.assertEqual(len(a), 69)
        self.assertEqual(len(b), 52)
        self.assertFalse(a & b)
        self.assertEqual(a | b, set(self.screens))
        self.assertTrue({"sort-video-filter", "sort-video-preview", "sort-video-completed", "sort-all-media-filter"} <= a)
        self.assertIn("review-scrolled-return", a)
        self.assertIn("review-expanded-selected", b)
        self.assertTrue({"similarity-compare-a", "similarity-compare-b", "similarity-compare-multiple", "similarity-compare-from-results", "gallery-compare-selection", "gallery-compare-b", "gallery-compare-correction", "gallery-compare-excluded", "gallery-compare-split", "review-filter-editor"} <= b)
        with self.assertRaises(ValueError):
            screen_shard(self.screens[:-1], LANES[0])
        with self.assertRaises(ValueError):
            screen_shard(self.screens[:-1] + (self.screens[0],), LANES[0])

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
            self.assertIn("expected=30 actual=30 missing=0 unexpected=0 duplicates=0",
                          summary(LANES[1], b, "", 0))
            self.assertIn("missing=34 unexpected=30", summary(LANES[0], b, METRIC, 1))
            self.assertIn("duplicates=1", summary(LANES[1], b[1:] + [b[1]], "", 1))
            self.assertIn("MISSING_OR_AMBIGUOUS", summary(LANES[0], a, "", 1))

if __name__ == "__main__":
    unittest.main()
