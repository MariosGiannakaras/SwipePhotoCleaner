#!/usr/bin/env bash
# Capture the narrow synthetic gesture trace on the HOST as the device runs.
# If adb disappears, the trace already written remains readable; no artifacts.
set -euo pipefail
lane="${1:?Connected lane required}"
classes="$(python3 tools/connected_test_plan.py "$lane")"
trace="$(mktemp)"
adb logcat -v brief -s SPC_M07_GESTURE:I SPC_A05_PERF:I AndroidRuntime:E > "$trace" 2>&1 &
log_pid=$!
cleanup() {
    kill "$log_pid" 2>/dev/null || true
    wait "$log_pid" 2>/dev/null || true
    echo "M07_GESTURE_HOST_TRACE_BEGIN"
    tail -n 160 "$trace"
    echo "A05_PERFORMANCE_HOST_TRACE_BEGIN"
    grep -F "A05_PROVIDER_PASS" "$trace" || true
    # Preserve just the synthetic metric line for the same runner's compact
    # XML/metric summary; this is temporary and never uploaded as an artifact.
    if [[ -n "${RUNNER_TEMP:-}" ]]; then
        grep -F "A05_PROVIDER_PASS" "$trace" > "$RUNNER_TEMP/spc-a05-performance.txt" || true
    fi
    echo "A05_PERFORMANCE_HOST_TRACE_END"
    echo "M07_GESTURE_HOST_TRACE_END"
    rm -f "$trace"
}
trap cleanup EXIT
# Focused editor/grid evidence was collected in CI #45467207173.
# Each of the two disposable runners owns exactly 30 mandatory tests.
# Bound the long-running test command so a stalled emulator cannot consume
# the entire runner lifetime before partial evidence and summaries are emitted.
if timeout --signal=TERM --kill-after=30s 42m gradle :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$classes" --no-daemon --max-workers=2 --stacktrace; then
    exit 0
else
    result=$?
    echo "M07_EMULATOR_FAILURE_HOST_MEMORY"
    free -m || true
    adb devices -l || true
    # Kernel diagnostics may be inaccessible on the hosted runner.
    sudo dmesg --color=never 2>/dev/null | grep -Ei 'out of memory|oom-kill|killed process|segfault' | tail -n 30 || true
    python3 tools/log-m07-device-screens.py --shard "$lane" --allow-missing || true
    exit "$result"
fi
