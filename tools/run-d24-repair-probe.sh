#!/usr/bin/env bash
# Synthetic JPEGs only. Owned and separate-UID lanes use independent hosted emulators.
set -euo pipefail
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
adb shell getprop ro.build.fingerprint
app=com.marios.swipephotocleaner
scope="${SPC_D24_SCOPE:-owned}"
[[ "$scope" == owned || "$scope" == foreign || "$scope" == reindex ]]
klass="$app.data.MediaPerformanceDeviceTest"
method=boundedProviderScanThumbnailAndVerifiedMoveCosts
installed="$(adb shell pm list packages "$app" | tr -d '\r')"
test -z "$installed"
adb install app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
if [[ "$scope" != owned ]]; then
  adb install m06fixture/build/outputs/apk/debug/m06fixture-debug.apk
fi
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
  tag=SPC_D24_PROBE
  argument="$mode"
  if [[ "$scope" != owned ]]; then tag=SPC_D24_FOREIGN; argument="foreign-$mode"; fi
  adb logcat -c
  trap 'echo "D24_REPAIR_PROBE_TRACE_BEGIN mode=$mode"; adb logcat -d -v brief -s "$tag:I" AndroidRuntime:E || true; echo "D24_REPAIR_PROBE_TRACE_END mode=$mode"' EXIT
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly "$argument" \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$report"
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: class=$klass" "$report")" = 2
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: test=$method" "$report")" = 2
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$report")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$report")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_CODE: -1' "$report")" = 1
  grep -Fxq 'OK (1 test)' "$report"
  adb logcat -d -v brief -s "$tag:I" > "$trace"
  if [[ "$scope" == owned ]]; then
    test "$(grep -c "$marker " "$trace")" = 1
    test "$(grep -c 'REPAIR_JOURNAL_PROBE durable_intent_reopened=true replay_rejected=true ' "$trace")" = 1
    test "$(grep -c 'REPAIR_EXECUTOR_PROBE verified_stage=true replay_rejected=true owned_only=true' "$trace")" = 1
    expected_readers=4
    if [[ "$mode" == burst ]]; then expected_readers=6; fi
    test "$(grep -c 'REPAIR_READER_PROBE exact_row_bytes_identity=true alias_rejected=true' "$trace")" = "$expected_readers"
  elif [[ "$scope" == reindex ]]; then
    test "$mode" = reindex
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=false result=0$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=true result=-1$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_REINDEX_DENIAL unchanged=true selected_grant=false peer_grant=false$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_REINDEX_INTENT published_before=true selected_only=true$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_REINDEX_RETURN count=1$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_REINDEX_READBACK stage=immediate exact=true$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_REINDEX_READBACK stage=settled exact=true$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_REINDEX_READBACK ' "$trace")" = 2
    test "$(grep -c 'FOREIGN_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN$' "$trace")" = 1
    test "$(grep -Ec 'FOREIGN_REINDEX_EXCEPTION|FOREIGN_TIMESTAMP_ATTEMPT ' "$trace" || true)" = 0
  else
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=false result=0$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=true result=-1$' "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_EXECUTOR mode=$mode result=VERIFIED$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_PROBE mode=$mode verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true external_samsung=NOT_RUN$" "$trace")" = 1
    if [[ "$mode" == date ]]; then
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=1 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=2 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace")" = 2
    else
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace" || true)" = 0
    fi
  fi
  echo "D24_DIAGNOSTIC_EXECUTED mode=$mode; capability conclusions require actual readback"
)
# Isolate the provider-only hypothesis on its own fresh emulator.
if [[ "$scope" == reindex ]]; then
  set +e
  run_probe reindex FOREIGN_REINDEX_PROBE
  reindex_status=$?
  set -e
  echo "D24_REINDEX_DIAGNOSTIC_RESULTS reindex_exit=$reindex_status external_samsung=NOT_RUN"
  test "$reindex_status" = 0
  exit
fi
# Run both independent fixtures even if one fails. Burst first so a
# potentially outstanding date scanner cannot overlap a later mutation.
set +e
run_probe burst BURST_PROVIDER_PROBE
burst_status=$?
run_probe date DATE_PROVIDER_PROBE
date_status=$?
set -e
echo "D24_DIAGNOSTIC_RESULTS scope=$scope burst_exit=$burst_status date_exit=$date_status external_samsung=NOT_RUN"
test "$burst_status" = 0
test "$date_status" = 0
