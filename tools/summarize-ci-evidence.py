#!/usr/bin/env python3
"""Expose bounded CI evidence via step outputs, without artifacts or repo writes."""
import argparse
from collections import Counter
import os
from pathlib import Path
import re
from xml.etree import ElementTree as ET

COUNTS = ("tests", "failures", "errors", "skipped")
JVM_CASES = {
    "A11_limited": ("MediaOperationsRobolectricTest", "limitedReadAfterConsentRejectsMoveEvenWhenSourceIsReadable"),
    "A11_boundary": ("MediaOperationsRobolectricTest", "fullAccessLossAtDurableBoundaryReleasesJournalWithoutWrite"),
}
ANDROID_CASES = {
    "A05": ("MediaPerformanceDeviceTest", "boundedProviderScanThumbnailAndVerifiedMoveCosts"),
    "A09": ("RestoredPairRouteDeviceTest", "restoredPairRouteWaitsForMatchingRoomRowRatherThanMountingNullMode"),
    "A10": ("MediaStoreDeviceTest", "newPermissionRevisionClearsStaleGalleryButPreservesQueuedDecisions"),
}
ANDROID_STAGES = (
    "boot", "connected", "force_stop", "three_photo", "pre_provider",
    "selected", "revoke", "live_revoke", "screenshots",
)
CONNECTED_STAGES = ("boot", "connected", "screenshots")
NATIVE_STAGES = ("boot", "prepare", "force_stop", "three_photo", "pre_provider",
                 "selected", "revoke", "live_revoke", "screenshots")
# Only code identifiers and a source line derived from the synthetic JUnit
# report may appear in Jobs API metadata. Never include assertion messages.
IDENTIFIER = re.compile(r"[A-Za-z0-9_.$-]+")
PROJECT_FRAME = re.compile(
    r"\bat com\.marios\.swipephotocleaner\.[\w.$]+\(([\w]+\.(?:kt|java):\d+)\)"
)
PERF = re.compile(
    r"A05_PROVIDER_PASS fixtures=(\d+) catalog_rows=(\d+) "
    r"scan_ms=(\d+,\d+,\d+) thumbnail_12_ms=(\d+,\d+) "
    r"thumbnail_max_bytes=(\d+) preview_ms=(\d+) preview_bytes=(\d+) "
    r"pss_before_kb=(\d+) pss_after_kb=(\d+) jpeg_bytes=(\d+) "
    r"single_sha256_ms=(\d+) verified_move_ms=(\d+)"
)

def emit(output, key, value):
    # Only fixed labels, bounded code identifiers, XML-derived counts or
    # regex-validated metrics enter metadata. No raw traces or test messages.
    print(f"{key}: {value}")
    with output.open("a", encoding="utf-8") as handle:
        handle.write(f"{key}={value}\n")

def code_identifier(value, limit):
    return value[:limit] if IDENTIFIER.fullmatch(value) else "UNKNOWN"

def failed_case(case, issue):
    cls = code_identifier(case.get("classname", "").split(".")[-1], 42)
    method = code_identifier(case.get("name", ""), 80)
    issue_type = issue.get("type", "")
    if not issue_type:
        match = re.match(r"\s*([\w.$]+(?:Error|Exception|Failure))\b", issue.text or "")
        issue_type = match.group(1) if match else "UNKNOWN"
    kind = code_identifier(issue_type.split(".")[-1], 38)
    frame = PROJECT_FRAME.search(issue.text or "")
    location = frame.group(1)[:45] if frame else "NO_PROJECT_FRAME"
    return f"{cls}.{method} {kind} {location}"

def stage_evidence(path, stages=ANDROID_STAGES):
    expected = [f"{stage}:{state}" for stage in stages for state in ("START", "PASS")]
    observed = path.read_text(encoding="utf-8", errors="replace").splitlines() if path.is_file() else []
    if observed != expected[:len(observed)]:
        return "INVALID_LEDGER", False
    statuses = []
    for index, stage in enumerate(stages):
        status = "PASS" if len(observed) >= 2 * index + 2 else "INCOMPLETE" if len(observed) == 2 * index + 1 else "NOT_RUN"
        statuses.append(f"{stage}={status}")
    return " ".join(statuses), observed == expected

# These cases require separate instrumentation phases and are not part of
# the connected Gradle suite; recovery/upgrade workflows own their execution.
CONNECTED_EXCLUDED_CLASSES = {
    "com.marios.swipephotocleaner.data.SelectedPhotosDeviceTest",
    "com.marios.swipephotocleaner.data.ReleaseUpgradeDeviceTest",
}

def source_inventory(sources):
    expected = set()
    for path in sorted(sources.rglob("*Test.kt")):
        text = path.read_text(encoding="utf-8")
        annotations = re.findall(r"(?m)^\s*@Test\b", text)
        if not annotations:
            continue
        package = re.search(r"(?m)^package\s+([\w.]+)\s*$", text)
        methods = re.findall(r"(?m)^\s*@Test\s+fun\s+(\w+)\s*\(", text)
        if not package or len(methods) != len(annotations) or len(set(methods)) != len(methods):
            raise ValueError(f"Cannot enumerate all JUnit methods in {path.name}")
        cls = package.group(1) + "." + path.stem
        if cls not in CONNECTED_EXCLUDED_CLASSES:
            expected.update((cls, method) for method in methods)
    if not expected:
        raise ValueError("Empty connected Android test inventory")
    return expected

def run(args):
    if args.mode == "native":
        stages, ok = stage_evidence(args.stages, NATIVE_STAGES)
        emit(args.output, "stages", stages)
        return 0 if ok else 1
    reports = sorted(args.reports.rglob("TEST-*.xml"))
    totals = dict.fromkeys(COUNTS, 0)
    cases = JVM_CASES if args.mode == "jvm" else ANDROID_CASES
    statuses = {key: [] for key in cases}
    failed = []
    observed_tests = Counter()
    for report in reports:
        root = ET.parse(report).getroot()
        for key in COUNTS:
            totals[key] += int(root.get(key, "0"))
        for case in root.iter("testcase"):
            observed_tests[(case.get("classname", ""), case.get("name", ""))] += 1
            issues = list(case.findall("failure")) + list(case.findall("error"))
            if issues:
                failed.append(failed_case(case, issues[0]))
            for issue in issues:
                detail = issue.get("message") or (issue.text or "").strip()
                print("FAILED " + case.get("classname", "") + "." +
                      case.get("name", "") + ": " + detail[:1200])
            for label, (cls, method) in cases.items():
                if (case.get("classname", "").split(".")[-1] == cls and
                        case.get("name") == method):
                    statuses[label].append(
                        "FAIL" if issues else "SKIP" if case.find("skipped") is not None else "PASS"
                    )
    counts = " ".join(f"{key}={totals[key]}" for key in COUNTS)
    emit(args.output, "counts", counts)
    # Keep separate bounded metadata entries for the first two failed cases;
    # the counts still report every failure, including any not shown here.
    for index in range(2):
        emit(args.output, f"failure_{index + 1}", failed[index] if index < len(failed) else "NONE")
    emit(args.output, "additional_failures", str(max(0, len(failed) - 2)))
    ok = bool(reports) and totals["tests"] > 0 and not any(totals[k] for k in COUNTS[1:])
    if args.expected_tests is not None:
        ok = ok and totals["tests"] == args.expected_tests
    if args.sources is not None:
        try:
            expected = source_inventory(args.sources)
            missing = expected - observed_tests.keys()
            unexpected = observed_tests.keys() - expected
            duplicates = sum(count - 1 for count in observed_tests.values())
            valid = not missing and not unexpected and duplicates == 0 and totals["tests"] == len(expected)
            emit(args.output, "inventory",
                 f"expected={len(expected)} actual={sum(observed_tests.values())} "
                 f"missing={len(missing)} unexpected={len(unexpected)} duplicates={duplicates}")
            # Only project code identifiers, never raw assertion/fixture content.
            for cls, method in sorted(missing | unexpected):
                print(f"INVENTORY_DIFFERENCE {code_identifier(cls, 100)}.{code_identifier(method, 100)}")
            ok = ok and valid
        except (ValueError, OSError):
            emit(args.output, "inventory", "INVALID_SOURCE_INVENTORY")
            ok = False
    case_result = {
        key: values[0] if len(values) == 1 else "MISSING" if not values else "DUPLICATE"
        for key, values in statuses.items()
    }
    emit(args.output, "cases", " ".join(f"{k}={v}" for k, v in case_result.items()))
    ok = ok and all(value == "PASS" for value in case_result.values())
    if args.mode == "android":
        stages, stages_ok = stage_evidence(args.stages, CONNECTED_STAGES if args.lane == "connected" else ANDROID_STAGES)
        emit(args.output, "stages", stages)
        ok = ok and stages_ok
        trace = args.trace.read_text(encoding="utf-8", errors="replace") if args.trace.is_file() else ""
        matches = PERF.findall(trace)
        if len(matches) == 1:
            fixtures, rows, scans, thumbnails, thumb_bytes, preview_ms, preview_bytes, pss_before, pss_after, jpeg_bytes, hash_ms, move_ms = matches[0]
            emit(args.output, "perf_decode",
                 f"fixtures={fixtures} rows={rows} scan_ms={scans} thumbnail12_ms={thumbnails} "
                 f"thumb_bytes={thumb_bytes} preview_ms={preview_ms} preview_bytes={preview_bytes}")
            emit(args.output, "perf_move",
                 f"pss_before_kb={pss_before} pss_after_kb={pss_after} jpeg_bytes={jpeg_bytes} "
                 f"sha256_ms={hash_ms} verified_move_ms={move_ms}")
        else:
            emit(args.output, "perf_decode", "MISSING_OR_AMBIGUOUS")
            emit(args.output, "perf_move", "MISSING_OR_AMBIGUOUS")
            ok = False
    return 0 if ok else 1

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=("jvm", "android", "native"))
    parser.add_argument("--reports", type=Path)
    parser.add_argument("--lane", choices=("all", "connected"), default="all")
    parser.add_argument("--expected-tests", type=int)
    parser.add_argument("--sources", type=Path, help="Verify exact connected Android test inventory")
    parser.add_argument("--trace", type=Path)
    parser.add_argument("--stages", type=Path)
    parser.add_argument("--output", type=Path, default=os.environ.get("GITHUB_OUTPUT"))
    args = parser.parse_args()
    if (args.output is None or (args.mode != "native" and args.reports is None)
            or (args.mode in ("android", "native") and args.stages is None)
            or (args.mode == "android" and args.trace is None)):
        parser.error("output, mode-specific reports, stages and trace are required")
    if args.sources is not None and (args.mode != "android" or args.lane != "connected"):
        parser.error("source inventory applies only to the connected Android lane")
    raise SystemExit(run(args))
