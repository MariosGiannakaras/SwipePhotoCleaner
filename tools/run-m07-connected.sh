#!/usr/bin/env bash
# Capture the narrow synthetic gesture trace on the HOST as the device runs.
# If adb disappears, the trace already written remains readable; no artifacts.
set -euo pipefail
lane="${1:?Connected lane required}"
classes="$(python3 tools/connected_test_plan.py "$lane")"
trace="$(mktemp)"
adb logcat -v brief -s SPC_M07_GESTURE:I SPC_A05_PERF:I SPC_SIMILARITY:I SPC_CONSENT_STATE:I SPC_BATCH_NOTIFICATION:I NotificationService:W AndroidRuntime:E libc:F DEBUG:E > "$trace" 2>&1 &
log_pid=$!
cleanup() {
    kill "$log_pid" 2>/dev/null || true
    wait "$log_pid" 2>/dev/null || true
    echo "M07_GESTURE_HOST_TRACE_BEGIN"
    tail -n 160 "$trace"
    echo "M07_GESTURE_PHASE_TRACE_BEGIN"
    grep -F "SPC_M07_GESTURE" "$trace" | tail -n 100 || true
    echo "M07_GESTURE_PHASE_TRACE_END"
    # Preserve the bounded actual normal-clock release samples separately so
    # later gestures cannot evict this field-regression evidence from the tail.
    echo "M07_REAL_RELEASE_TRACE_BEGIN"
    grep -E 'real-release (right=|scale phase=)' "$trace" | tail -n 8 || true
    echo "M07_REAL_RELEASE_TRACE_END"
    echo "M07_SIMILARITY_PHASE_TRACE_BEGIN"
    grep -F "SPC_SIMILARITY" "$trace" | tail -n 30 || true
    echo "M07_SIMILARITY_PHASE_TRACE_END"
    echo "M07_CONSENT_STATE_TRACE_BEGIN"
    grep -F "SPC_CONSENT_STATE" "$trace" | tail -n 5 || true
    echo "M07_CONSENT_STATE_TRACE_END"
    echo "M07_BATCH_NOTIFICATION_TRACE_BEGIN"
    grep -E 'SPC_BATCH_NOTIFICATION|NotificationService.*com[.]marios[.]swipephotocleaner' "$trace" | tail -n 40 || true
    echo "M07_BATCH_NOTIFICATION_TRACE_END"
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
# Each of the two disposable runners owns its exact disjoint test inventory.
# Bound the long-running test command so a stalled emulator cannot consume
# the entire runner lifetime before partial evidence and summaries are emitted.
if timeout --signal=TERM --kill-after=30s 42m gradle :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$classes" --no-daemon --max-workers=2 --stacktrace; then
    exit 0
else
    result=$?
    echo "M07_EMULATOR_FAILURE_DIAGNOSTICS"
    free -m || true
    adb devices -l || true
    # App and instrumentation share the target process. Collect bounded OS
    # cause-of-exit evidence before teardown, including native crashes and
    # low-memory/ANR kills not emitted under AndroidRuntime.
    echo "M07_ANDROID_CRASH_BUFFER_BEGIN"
    timeout 15s adb logcat -b crash -d -v threadtime -t 120 || true
    echo "M07_ANDROID_CRASH_BUFFER_END"
    echo "M07_ANDROID_EXIT_INFO_BEGIN"
    timeout 15s adb shell dumpsys activity exit-info com.marios.swipephotocleaner | head -n 100 || true
    echo "M07_ANDROID_EXIT_INFO_END"
    echo "M07_ANDROID_PROCESS_EVENTS_BEGIN"
    timeout 15s adb logcat -b events -d -v brief | grep -E 'am_(crash|kill|proc_died|anr|low_memory)|lmk' | grep -F 'com.marios.swipephotocleaner' | tail -n 50 || true
    echo "M07_ANDROID_PROCESS_EVENTS_END"
    python3 tools/check-emulator-display.py --diagnostics-only || true
    # Kernel diagnostics may be inaccessible on the hosted runner.
    sudo dmesg --color=never 2>/dev/null | grep -Ei 'out of memory|oom-kill|killed process|segfault' | tail -n 30 || true
    python3 tools/log-m07-device-screens.py --shard "$lane" --allow-missing || true
    exit "$result"
fi
