#!/usr/bin/env python3
"""Expose bounded CI evidence via step outputs, without artifacts or repo writes."""
import argparse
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
PERF = re.compile(
    r"A05_PROVIDER_PASS fixtures=(\d+) catalog_rows=(\d+) "
    r"scan_ms=(\d+,\d+,\d+) thumbnail_12_ms=(\d+,\d+) "
    r"thumbnail_max_bytes=(\d+) preview_ms=(\d+) preview_bytes=(\d+) "
    r"pss_before_kb=(\d+) pss_after_kb=(\d+) jpeg_bytes=(\d+) "
    r"single_sha256_ms=(\d+) verified_move_ms=(\d+)"
)

def emit(output, key, value):
    # Only fixed labels and XML-derived numbers or regex-validated metrics
    # enter step metadata. No raw process traces, file names or test messages.
    print(f"{key}: {value}")
    with output.open("a", encoding="utf-8") as handle:
        handle.write(f"{key}={value}\n")

def run(args):
    reports = sorted(args.reports.rglob("TEST-*.xml"))
    totals = dict.fromkeys(COUNTS, 0)
    cases = JVM_CASES if args.mode == "jvm" else ANDROID_CASES
    statuses = {key: [] for key in cases}
    for report in reports:
        root = ET.parse(report).getroot()
        for key in COUNTS:
            totals[key] += int(root.get(key, "0"))
        for case in root.iter("testcase"):
            issues = list(case.findall("failure")) + list(case.findall("error"))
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
    ok = bool(reports) and totals["tests"] > 0 and not any(totals[k] for k in COUNTS[1:])
    case_result = {
        key: values[0] if len(values) == 1 else "MISSING" if not values else "DUPLICATE"
        for key, values in statuses.items()
    }
    emit(args.output, "cases", " ".join(f"{k}={v}" for k, v in case_result.items()))
    ok = ok and all(value == "PASS" for value in case_result.values())
    if args.mode == "android":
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
    parser.add_argument("mode", choices=("jvm", "android"))
    parser.add_argument("--reports", type=Path, required=True)
    parser.add_argument("--trace", type=Path)
    parser.add_argument("--output", type=Path, default=os.environ.get("GITHUB_OUTPUT"))
    args = parser.parse_args()
    if args.output is None or (args.mode == "android" and args.trace is None):
        parser.error("output and (for android) trace are required")
    raise SystemExit(run(args))
