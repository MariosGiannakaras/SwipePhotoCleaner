#!/usr/bin/env python3
"""Fail-closed matched A05 evidence parser; timing results are not a phone SLA."""
import json
import re
import statistics
import sys
from pathlib import Path

ORDER = "ABBABAAB"
FIELDS = ("fixtures", "catalog_rows", "scan_ms", "thumbnail_12_ms",
          "thumbnail_max_bytes", "preview_ms", "preview_bytes", "pss_before_kb",
          "pss_after_kb", "jpeg_bytes", "single_sha256_ms", "verified_move_ms")

def parse(trial, arm, instrumentation, log):
    if not 1 <= trial <= len(ORDER) or ORDER[trial-1] != arm:
        raise ValueError("unexpected trial order")
    if len(re.findall(r"^OK \(1 test\)\s*$", instrumentation, re.M)) != 1 or len(re.findall(r"^INSTRUMENTATION_CODE: -1\s*$", instrumentation, re.M)) != 1:
        raise ValueError("missing exact completed single-test instrumentation result")
    if re.findall(r"^INSTRUMENTATION_STATUS_CODE: (-?\d+)\s*$", instrumentation, re.M) != ["1", "0"]:
        raise ValueError("unexpected instrumentation status sequence")
    for key, expected in (("class", "com.marios.swipephotocleaner.data.MediaPerformanceDeviceTest"),
                          ("test", "boundedProviderScanThumbnailAndVerifiedMoveCosts")):
        if re.findall(r"^INSTRUMENTATION_STATUS: " + key + r"=(.*)$", instrumentation, re.M) != [expected, expected]:
            raise ValueError("unexpected instrumentation identity")
    if re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed", instrumentation):
        raise ValueError("instrumentation failure")
    markers = [line.split("A05_PROVIDER_PASS ", 1)[1] for line in log.splitlines() if "A05_PROVIDER_PASS " in line]
    if len(markers) != 1:
        raise ValueError("missing or duplicate metric marker")
    pairs = [part.split("=", 1) for part in markers[0].split()]
    if tuple(key for key, _ in pairs) != FIELDS:
        raise ValueError("unexpected metric inventory")
    metrics = {k: [int(x) for x in v.split(",")] if k in ("scan_ms", "thumbnail_12_ms") else int(v) for k, v in pairs}
    if metrics["fixtures"] != 49 or metrics["catalog_rows"] != 49 or metrics["jpeg_bytes"] != 2592798:
        raise ValueError("nonmatching synthetic catalog or original bytes")
    if len(metrics["scan_ms"]) != 3 or len(metrics["thumbnail_12_ms"]) != 2:
        raise ValueError("unexpected sample count")
    if any(n < 0 for v in metrics.values() for n in (v if isinstance(v, list) else [v])):
        raise ValueError("negative measurement")
    return {"trial": trial, "arm": arm, **metrics, "scan_median_ms": statistics.median(metrics["scan_ms"])}

def summarize(rows):
    if [(r["trial"], r["arm"]) for r in rows] != list(enumerate(ORDER, 1)):
        raise ValueError("incomplete or reordered observations")
    for field in ("thumbnail_max_bytes", "preview_bytes", "jpeg_bytes", "catalog_rows"):
        if len({r[field] for r in rows}) != 1:
            raise ValueError("unequal fixture workload: " + field)
    result = {}
    for arm in "AB":
        group = [r for r in rows if r["arm"] == arm]
        result[arm] = {key: {"values": [r[key] for r in group], "median": statistics.median(r[key] for r in group)}
                       for key in ("scan_median_ms", "verified_move_ms", "preview_ms", "single_sha256_ms")}
    return result

def self_test():
    status = ("INSTRUMENTATION_STATUS: class=com.marios.swipephotocleaner.data.MediaPerformanceDeviceTest\n"
              "INSTRUMENTATION_STATUS: test=boundedProviderScanThumbnailAndVerifiedMoveCosts\n")
    inst = status + "INSTRUMENTATION_STATUS_CODE: 1\n" + status + "INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n"
    marker = "A05_PROVIDER_PASS fixtures=49 catalog_rows=49 scan_ms=62,17,19 thumbnail_12_ms=302,176 thumbnail_max_bytes=1228800 preview_ms=116 preview_bytes=1396736 pss_before_kb=108062 pss_after_kb=108296 jpeg_bytes=2592798 single_sha256_ms=28 verified_move_ms=290"
    rows = [parse(i, arm, inst, marker) for i, arm in enumerate(ORDER, 1)]
    assert summarize(rows)["A"]["scan_median_ms"]["median"] == 19
    assert summarize(rows)["B"]["verified_move_ms"]["median"] == 290
    for bad_inst, bad_log in ((inst.replace("-1", "0"), marker), (inst + "FAILURES!!!", marker),
                              (inst.replace("STATUS_CODE: 0", "STATUS_CODE: -2"), marker),
                              (inst.replace("test=boundedProvider", "test=wrongProvider"), marker),
                              (inst, marker + "\n" + marker), (inst, marker.replace("catalog_rows=49", "catalog_rows=50")),
                              (inst, marker.replace("62,17,19", "62,17")), (inst, marker.replace("move_ms=290", "move_ms=-1"))):
        try:
            parse(1, "A", bad_inst, bad_log)
        except ValueError:
            pass
        else:
            raise AssertionError("invalid input accepted")
    try:
        summarize(rows[:-1])
    except ValueError:
        pass
    else:
        raise AssertionError("incomplete run accepted")
    print("A05_MATCHED_PARSER_SELFTEST=PASS")

if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        self_test()
    elif len(sys.argv) == 6 and sys.argv[1] == "--trial":
        print(json.dumps(parse(int(sys.argv[2]), sys.argv[3], Path(sys.argv[4]).read_text(), Path(sys.argv[5]).read_text()), sort_keys=True))
    elif len(sys.argv) == 3 and sys.argv[1] == "--summary":
        rows = [json.loads((Path(sys.argv[2]) / f"{i}.json").read_text()) for i in range(1, len(ORDER)+1)]
        print("A05_MATCHED_SUMMARY " + json.dumps(summarize(rows), sort_keys=True))
        print("A05_MATCHED_EVIDENCE=PASS (measurement only; interpretation separate)")
    else:
        raise SystemExit("invalid usage")
