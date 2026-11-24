#!/usr/bin/env bash
# Capture the narrow synthetic gesture trace on the HOST as the device runs.
# If adb disappears, the trace already written remains readable; no artifacts.
set -euo pipefail
trace="$(mktemp)"
adb logcat -v brief -s SPC_M07_GESTURE:I AndroidRuntime:E > "$trace" 2>&1 &
log_pid=$!
cleanup() {
    kill "$log_pid" 2>/dev/null || true
    wait "$log_pid" 2>/dev/null || true
    echo "M07_GESTURE_HOST_TRACE_BEGIN"
    tail -n 160 "$trace"
    echo "M07_GESTURE_HOST_TRACE_END"
    rm -f "$trace"
}
trap cleanup EXIT
# First isolate the three pending editor/grid assertions from the long suite.
# Preserve their XML totals and exact PNGs in host logs before a later test
# can disconnect the emulator. The full original suite still runs if green.
class=com.marios.swipephotocleaner.data.MediaStoreDeviceTest
focused="${class}#pairEditorUiPreservesQueuedOldDestinationAcrossRestart,${class}#settingsExclusionFiltersNestedPhotosButStillAllowsTargetFolder,${class}#scrolledReviewReturnsToExactGridOffsetAfterPreview"
screens=(editor-populated-long editor-duplicate-disabled editor-excluded-source review-scrolled-before review-scrolled-return)
focused_result=0
gradle :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$focused" --no-daemon --stacktrace || focused_result=$?
# Gradle's subsequent full invocation may replace these XML files.
xml_result=0
python3 - <<'PY' || xml_result=$?
from pathlib import Path
from xml.etree import ElementTree as ET

expected = {
    "pairEditorUiPreservesQueuedOldDestinationAcrossRestart",
    "settingsExclusionFiltersNestedPhotosButStillAllowsTargetFolder",
    "scrolledReviewReturnsToExactGridOffsetAfterPreview",
}
cases = [case for path in Path("app/build/outputs/androidTest-results/connected").rglob("TEST-*.xml")
         for case in ET.parse(path).getroot().iter("testcase")]
names = {case.get("name") for case in cases}
passed = 0
for case in cases:
    problems = [p for p in case if p.tag in ("failure", "error", "skipped")]
    if problems:
        print("M07_FOCUSED_FAILED", case.get("name"), [(p.get("message") or p.text or "")[:1400] for p in problems])
    else:
        passed += 1
print(f"M07_FOCUSED_JUNIT passed={passed} executed={len(cases)} expected=3")
if names != expected or len(cases) != 3 or passed != 3:
    raise SystemExit(1)
PY
if [[ "$focused_result" -ne 0 || "$xml_result" -ne 0 ]]; then
    python3 tools/log-m07-device-screens.py --allow-missing --only "${screens[@]}" || true
    exit 1
fi
python3 tools/log-m07-device-screens.py --only "${screens[@]}"
# Do not allow focused captures to satisfy the later full-suite capture gate.
for screen in "${screens[@]}"; do
    adb shell rm -f "/data/local/tmp/SwipePhotoCleanerM07/$screen.png"
done
if gradle :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.notClass=com.marios.swipephotocleaner.data.SelectedPhotosDeviceTest --no-daemon --stacktrace; then
    exit 0
else
    result=$?
    echo "M07_EMULATOR_FAILURE_HOST_MEMORY"
    free -m || true
    adb devices -l || true
    # Kernel diagnostics may be inaccessible on the hosted runner.
    sudo dmesg --color=never 2>/dev/null | grep -Ei 'out of memory|oom-kill|killed process|segfault' | tail -n 30 || true
    python3 tools/log-m07-device-screens.py --allow-missing || true
    exit "$result"
fi
