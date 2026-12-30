#!/usr/bin/env bash
# Capture the narrow synthetic gesture trace on the HOST as the device runs.
# If adb disappears, the trace already written remains readable; no artifacts.
set -euo pipefail
lane="${1:?Connected lane required}"
classes="$(python3 tools/connected_test_plan.py "$lane")"
trace="$(mktemp)"
adb logcat -v brief -s SPC_M07_GESTURE:I SPC_A05_PERF:I SPC_DATE_REPAIR_FIXTURE:I SPC_D24_PROBE:I SPC_SIMILARITY:I SPC_CONSENT_STATE:I SPC_BATCH_NOTIFICATION:I SPC_AUDIT_A11Y:I NotificationService:W ActivityManager:I ActivityTaskManager:I lmkd:I lowmemorykiller:I AndroidRuntime:E libc:F DEBUG:E > "$trace" 2>&1 &
log_pid=$!
motion_pid=""
motion_dir=""
cleanup() {
    if [[ -n "$motion_pid" ]]; then
        kill "$motion_pid" 2>/dev/null || true
        wait "$motion_pid" 2>/dev/null || true
    fi
    if [[ -n "$motion_dir" ]]; then
        echo "M07_REAL_RELEASE_PHYSICAL_DISPLAY_BEGIN"
        cat "$motion_dir/watcher.log" || true
        echo "M07_REAL_RELEASE_PHYSICAL_DISPLAY_END"
        adb shell rm -f /data/local/tmp/spc-d15-right-ready /data/local/tmp/spc-d15-right-result \
            /data/local/tmp/spc-d15-left-ready /data/local/tmp/spc-d15-left-result || true
        rm -rf "$motion_dir"
    fi
    kill "$log_pid" 2>/dev/null || true
    wait "$log_pid" 2>/dev/null || true
    echo "M07_GESTURE_HOST_TRACE_BEGIN"
    tail -n 160 "$trace"
    echo "M07_GESTURE_PHASE_TRACE_BEGIN"
    grep -F "SPC_M07_GESTURE" "$trace" | tail -n 100 || true
    echo "M07_GESTURE_PHASE_TRACE_END"
    # Preserve bounded select-all input/failure diagnostics even if later
    # gesture tests fill the general tail. No extra acceptance marker.
    echo "AUDIT_REVIEW_SELECTION_TRACE_BEGIN"
    grep -E 'SPC_M07_GESTURE.*AUDIT_REVIEW_SELECT_(INPUT|FAILURE) ' "$trace" | tail -n 40 || true
    echo "AUDIT_REVIEW_SELECTION_TRACE_END"
    echo "AUDIT_FIXTURE_TERMINAL_TRACE_BEGIN"
    grep -E 'SPC_M07_GESTURE.*AUDIT_(TEST_QUEUE_CLEANUP|SORT_TERMINAL_FAILURE) ' "$trace" | tail -n 40 || true
    echo "AUDIT_FIXTURE_TERMINAL_TRACE_END"
    # Preserve the bounded actual normal-clock release samples separately so
    # later gestures cannot evict this field-regression evidence from the tail.
    echo "M07_REAL_RELEASE_TRACE_BEGIN"
    grep -E 'real-release (right=|scale phase=|clock right=)' "$trace" | tail -n 16 || true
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
    echo "AUDIT_ACCESSIBILITY_TRACE_BEGIN"
    grep -E "SPC_AUDIT_A11Y.*(D26_SPC09_SWITCH|D26_SPC10_CALENDAR|AUDIT_PAIR_FOCUS|AUDIT_BATCH_STATUS_OBSERVED|AUDIT_REVIEW_ROTATION_PASS|AUDIT_PREDICTIVE_BACK_OBSERVED) " "$trace" | tail -n 12 || true
    echo "AUDIT_ACCESSIBILITY_TRACE_END"
    echo "A05_PERFORMANCE_HOST_TRACE_BEGIN"
    grep -F "A05_PROVIDER_PASS" "$trace" || true
    # Preserve just the synthetic metric line for the same runner's compact
    # XML/metric summary; this is temporary and never uploaded as an artifact.
    if [[ -n "${RUNNER_TEMP:-}" ]]; then
        grep -F "A05_PROVIDER_PASS" "$trace" > "$RUNNER_TEMP/spc-a05-performance.txt" || true
    fi
    echo "A05_PERFORMANCE_HOST_TRACE_END"
    echo "AUDIT_RESOURCE_TRACE_BEGIN"
    grep -E "SPC_A05_PERF.*AUDIT_(RESOURCE|VIDEO)_CYCLES_PASS " "$trace" || true
    echo "AUDIT_RESOURCE_TRACE_END"
    # Synthetic A05 fixture only: retain exact provider outcome and bounded
    # row revision diagnostics, separate from the performance metric parser.
    echo "A05_DATE_REPAIR_FIXTURE_TRACE_BEGIN"
    grep -F "SPC_DATE_REPAIR_FIXTURE" "$trace" | tail -n 40 || true
    echo "A05_DATE_REPAIR_FIXTURE_TRACE_END"
    echo "D24_REPAIR_PROBE_TRACE_BEGIN"
    grep -F "SPC_D24_PROBE" "$trace" | tail -n 40 || true
    echo "D24_REPAIR_PROBE_TRACE_END"
    echo "M07_GESTURE_HOST_TRACE_END"
    rm -f "$trace"
}
trap cleanup EXIT
if [[ "$lane" == motion ]]; then
    motion_dir="$(mktemp -d)"
    python3 tools/verify-swipe-motion.py watch "$trace" "$motion_dir" > "$motion_dir/watcher.log" 2>&1 &
    motion_pid=$!
    for _ in $(seq 1 100); do
        [[ -f "$motion_dir/ready" ]] && break
        kill -0 "$motion_pid" 2>/dev/null || break
        sleep .1
    done
    test -f "$motion_dir/ready"
fi
# Focused editor/grid evidence was collected in CI #45467207173.
# Each disposable runner owns its exact disjoint test inventory.
# Bound the long-running test command so a stalled emulator cannot consume
# the entire runner lifetime before partial evidence and summaries are emitted.
workers=2
if [[ "$lane" == motion ]]; then workers=1; fi
result=0
timeout --signal=TERM --kill-after=30s 42m gradle :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$classes" --no-daemon --max-workers="$workers" --stacktrace || result=$?
# #232: Gradle returned 0 for testRunFailed / Process crashed. Do not mark
# the connected stage PASS or proceed to screenshots before checking the
# exact JUnit method inventory and outcomes while the guest is still alive.
if [[ "$result" == 0 ]]; then
    report_summary="$(mktemp)"
    python3 tools/summarize-ci-evidence.py android --lane connected --shard "$lane" \
        --sources app/src/androidTest/java --reports app/build/outputs/androidTest-results/connected \
        --reports-only --output "$report_summary" || result=$?
    rm -f "$report_summary"
fi
# A05 includes both owned-media probes; require positive ordered evidence,
# not just the successful JUnit method or a repeated separate owned lane.
if [[ "$result" == 0 && "$lane" == connected ]]; then
    python3 tools/check-d24-owned-trace.py both "$trace" || result=$?
fi
# Require the two new bounded resource observations only in the owning lane.
if [[ "$result" == 0 && "$lane" == connected ]]; then
    for marker in AUDIT_RESOURCE_CYCLES_PASS AUDIT_VIDEO_CYCLES_PASS; do
        count="$(grep -Ec "SPC_A05_PERF.*${marker} " "$trace" || true)"
        if [[ "$count" != 1 ]]; then
            echo "AUDIT_RESOURCE_EVIDENCE_REFUSED marker=$marker count=$count"
            result=1
        fi
    done
fi
# Retain exact conditional accessibility observations; presence is not a size/label verdict.
if [[ "$result" == 0 && "$lane" == connected ]]; then
    for marker in D26_SPC09_SWITCH D26_SPC10_CALENDAR AUDIT_PAIR_FOCUS AUDIT_BATCH_STATUS_OBSERVED AUDIT_REVIEW_ROTATION_PASS AUDIT_PREDICTIVE_BACK_OBSERVED; do
        count="$(grep -Ec "SPC_AUDIT_A11Y.*${marker} " "$trace" || true)"
        if [[ "$count" != 1 ]]; then
            echo "AUDIT_ACCESSIBILITY_EVIDENCE_REFUSED marker=$marker count=$count"
            result=1
        fi
    done
    if [[ "$result" == 0 ]]; then
        echo "AUDIT_ACCESSIBILITY_EVIDENCE_CAPTURED count=6 (interpretation separate)"
    fi
fi
if [[ "$result" == 0 ]]; then
    if [[ -n "$motion_pid" ]]; then
        # Both direction-specific native assertions already required the
        # host PASS acknowledgments. Also require the recorder's own exit.
        wait "$motion_pid"
        motion_pid=""
        grep -Fxq 'SWIPE_HOST_BOTH_DIRECTIONS_PASS' "$motion_dir/watcher.log"
    fi
    exit 0
else
    echo "M07_EMULATOR_FAILURE_DIAGNOSTICS result=$result"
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
    # The Android Gradle plugin may uninstall the target before exit-info
    # is queried. Preserve the live bounded process-manager tail as well.
    # This is diagnostic only; it cannot change the failed test outcome.
    echo "M07_ANDROID_LIVE_PROCESS_CAUSE_BEGIN"
    grep -E 'ActivityManager|ActivityTaskManager|lmkd|lowmemorykiller' "$trace" | grep -Ei 'com[.]marios[.]swipephotocleaner|low.memory|oom|killing|killed process' | tail -n 60 || true
    echo "M07_ANDROID_LIVE_PROCESS_CAUSE_END"
    echo "M07_ANDROID_PROCESS_EVENTS_BEGIN"
    timeout 15s adb logcat -b events -d -v brief | grep -E 'am_(crash|kill|proc_start|proc_died|anr|low_memory)|lmk' | grep -F 'com.marios.swipephotocleaner' | tail -n 50 || true
    echo "M07_ANDROID_PROCESS_EVENTS_END"
    python3 tools/check-emulator-display.py --diagnostics-only || true
    # Kernel diagnostics may be inaccessible on the hosted runner.
    sudo dmesg --color=never 2>/dev/null | grep -Ei 'out of memory|oom-kill|killed process|segfault' | tail -n 30 || true
    if [[ "$lane" != motion ]]; then
        python3 tools/log-m07-device-screens.py --shard "$lane" --allow-missing || true
    fi
    exit "$result"
fi
