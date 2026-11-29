#!/usr/bin/env bash
# M06 ephemeral emulator only. No personal photos or distributed APK.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
case_name="$app.data.MediaStoreDeviceTest#interruptedMoveIsReconciledUsingActualProviderAndSha256"
# Instrumentation can report "Process crashed" without a Java stack in stdout.
# Capture bounded synthetic-emulator diagnostics before the runner kills it,
# preserving the original failed status; never retry a partially staged journal.
report_failure() {
  local result=$?
  if (( result != 0 )); then
    echo "::group::M06 force-stop failure diagnostics (exit=$result)"
    timeout 15s adb logcat -d -b crash -t 120 || true
    timeout 15s adb logcat -d -t 200 -s AndroidRuntime:E ActivityManager:W TestRunner:I '*:S' || true
    echo "::endgroup::"
  fi
  return "$result"
}
trap report_failure EXIT
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell am instrument -w -e class "$case_name" -e m06_force_stop_phase stage "$runner" | tee /tmp/m06-force-stop-stage.log
grep -Fq "OK (1 test)" /tmp/m06-force-stop-stage.log
# Instrumentation is allowed to terminate its target process after OK.
# Start a fresh real MainActivity WITHOUT gallery permission, so its normal
# startup cannot reconcile staged rows until AFTER the external force-stop.
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
adb shell am start -W -n "$app/.MainActivity"
pid_before="$(adb shell pidof "$app" | tr -d '\r' || true)"
if [[ -z "$pid_before" ]]; then
  echo "::error::No live foreground debug app PID after stage; no force-stop evidence"
  exit 1
fi
echo "M06_FORCESTOP_BEFORE pid=$pid_before"
adb shell am force-stop "$app"
pid_after="$(adb shell pidof "$app" | tr -d '\r' || true)"
if [[ -n "$pid_after" ]]; then
  echo "::error::Target PID survived force-stop: $pid_after"
  exit 1
fi
echo "M06_FORCESTOP_CONFIRMED old_pid=$pid_before"
# Regrant access only AFTER the proven OS kill. The newly launched
# production MainActivity can now automatically reconcile the disk journal.
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell am start -W -n "$app/.MainActivity"
pid_restarted="$(adb shell pidof "$app" | tr -d '\r' || true)"
if [[ -z "$pid_restarted" || "$pid_restarted" == "$pid_before" ]]; then
  echo "::error::No distinct live app PID after force-stop/relaunch"
  exit 1
fi
echo "M06_FORCESTOP_RELAUNCHED pid=$pid_restarted"
# Starting instrumentation may replace this process; the verifying case
# launches production MainActivity in its own process and waits for its
# asynchronous recovery rather than directly calling reconciliation.
adb shell am instrument -w -e class "$case_name" -e m06_force_stop_phase verify "$runner" | tee /tmp/m06-force-stop-verify.log
grep -Fq "OK (1 test)" /tmp/m06-force-stop-verify.log
echo "M06_FORCESTOP_RECOVERY_VERIFIED two standalone instrumentation invocations beyond the regular suite"
