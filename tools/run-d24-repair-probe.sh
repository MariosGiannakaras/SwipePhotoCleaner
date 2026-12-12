#!/usr/bin/env bash
# Owned synthetic JPEGs only. Run inside a fresh hosted diagnostic emulator.
set -euo pipefail
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
adb shell getprop ro.build.fingerprint
app=com.marios.swipephotocleaner
klass="$app.data.MediaPerformanceDeviceTest"
method=boundedProviderScanThumbnailAndVerifiedMoveCosts
installed="$(adb shell pm list packages "$app" | tr -d '\r')"
test -z "$installed"
adb install app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell pm grant "$app" android.permission.ACCESS_MEDIA_LOCATION
report="$(mktemp)"
trace="$(mktemp)"
cleanup() {
  rm -f "$report" "$trace"
}
trap cleanup EXIT
run_probe() (
  set -euo pipefail
  mode="$1"
  marker="$2"
  adb logcat -c
  trap 'echo "D24_REPAIR_PROBE_TRACE_BEGIN mode=$mode"; adb logcat -d -v brief -s SPC_D24_PROBE:I AndroidRuntime:E || true; echo "D24_REPAIR_PROBE_TRACE_END mode=$mode"' EXIT
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly "$mode" \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$report"
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: class=$klass" "$report")" = 2
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: test=$method" "$report")" = 2
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$report")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$report")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_CODE: -1' "$report")" = 1
  grep -Fxq 'OK (1 test)' "$report"
  adb logcat -d -v brief -s SPC_D24_PROBE:I > "$trace"
  test "$(grep -c "$marker " "$trace")" = 1
  test "$(grep -c 'REPAIR_JOURNAL_PROBE durable_intent_reopened=true replay_rejected=true ' "$trace")" = 1
  test "$(grep -c 'REPAIR_EXECUTOR_PROBE verified_stage=true replay_rejected=true owned_only=true' "$trace")" = 1
  expected_readers=4
  if [[ "$mode" == burst ]]; then expected_readers=6; fi
  test "$(grep -c 'REPAIR_READER_PROBE exact_row_bytes_identity=true alias_rejected=true' "$trace")" = "$expected_readers"
  echo "D24_DIAGNOSTIC_EXECUTED mode=$mode; capability conclusions require actual readback"
)
# Run both independent fixtures even if one fails. Burst first so a
# potentially outstanding date scanner cannot overlap a later mutation.
set +e
run_probe burst BURST_PROVIDER_PROBE
burst_status=$?
run_probe date DATE_PROVIDER_PROBE
date_status=$?
set -e
echo "D24_DIAGNOSTIC_RESULTS burst_exit=$burst_status date_exit=$date_status external_samsung=NOT_RUN"
test "$burst_status" = 0
test "$date_status" = 0
