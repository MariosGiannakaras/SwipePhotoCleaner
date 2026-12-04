#!/usr/bin/env bash
# M06-E synthetic-only Android test; durable journal then external force-stop
# before MediaStore.update, followed by genuine new system approval on retry.
# This does not claim a kill *inside* the MediaStore provider syscall.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
case_name="$app.data.MediaStoreDeviceTest#interruptedMoveIsReconciledUsingActualProviderAndSha256"
stage_log=/tmp/m06-before-provider-stage.log

# This stage is never replayed after a failure. Capture the target/app-test
# process exit reason before emulator teardown, just as the force-stop lane
# does; instrumentation can return "Process crashed." with exit status 0.
report_failure() {
  local result=$?
  if (( result != 0 )); then
    echo "::group::M06 pre-provider failure diagnostics (exit=$result)"
    test ! -f "$stage_log" || tail -n 100 "$stage_log" || true
    timeout 15s adb logcat -d -b crash -t 120 || true
    timeout 15s adb logcat -d -b main -b system -s AndroidRuntime:E ActivityManager:I ActivityTaskManager:I Instrumentation:I TestRunner:I '*:S' | tail -n 180 || true
    timeout 15s adb shell dumpsys activity exit-info "$app" | head -n 100 || true
    timeout 15s adb shell dumpsys activity exit-info "$app.test" | head -n 60 || true
    timeout 15s adb logcat -d -b events -v brief | grep -E 'am_(crash|kill|proc_died|anr|low_memory|proc_start)|lmk' | grep -F "$app" | tail -n 60 || true
    echo "::endgroup::"
  fi
  return "$result"
}
trap report_failure EXIT

adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell am force-stop "$app"
# A freshly replaced APK and previous foreground process must be fully gone
# before the new instrumentation launch. Observe the actual PID boundary;
# do not restart/retry the mutation if Android cannot establish it.
for package in "$app" "$app.test"; do
  for attempt in $(seq 1 30); do
    running="$(adb shell pidof "$package" | tr -d '\r' || true)"
    [[ -z "$running" ]] && break
    sleep 0.2
  done
  [[ -z "$running" ]] || { echo "::error::Previous process still present: $package ($running)"; exit 1; }
done
# Clear only this stage's narrow marker buffer before its single launch.
adb logcat -c
adb shell am instrument -w -e class "$case_name" \
  -e m06_pre_provider_phase stage "$runner" >"$stage_log" 2>&1 &
stage_shell_pid=$!
ready=0
for attempt in $(seq 1 100); do
  if adb logcat -d -s M06_PRE_PROVIDER:I '*:S' | grep -Fq 'M06_PRE_PROVIDER_DURABLE_BOUNDARY_READY'; then
    ready=1
    break
  fi
  if ! kill -0 "$stage_shell_pid" 2>/dev/null; then
    echo "::error::Stage test exited before writing durable in-flight journal"
    cat "$stage_log"
    exit 1
  fi
  sleep 0.3
done
if [[ "$ready" != 1 ]]; then
  echo "::error::No actual pre-provider durable-journal marker observed"
  cat "$stage_log"
  adb shell am force-stop "$app" || true
  exit 1
fi
old_pid="$(adb shell pidof "$app" | tr -d '\r' || true)"
[[ -n "$old_pid" ]] || { echo "::error::No live PID at pre-provider boundary"; exit 1; }
echo "M06_PRE_PROVIDER_BOUNDARY_PID=$old_pid"
adb shell am force-stop "$app"
survivor="$(adb shell pidof "$app" | tr -d '\r' || true)"
[[ -z "$survivor" ]] || { echo "::error::App survived OS force-stop"; exit 1; }
echo "M06_PRE_PROVIDER_KILL_CONFIRMED old_pid=$old_pid"
wait "$stage_shell_pid" || true

# Don't allow normal MainActivity to reconcile until a fresh foreground
# process is demonstrably launched; use the existing denied-access path.
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
adb shell am start -W -n "$app/.MainActivity"
new_pid="$(adb shell pidof "$app" | tr -d '\r' || true)"
[[ -n "$new_pid" ]] || { echo "::error::No fresh MainActivity PID"; exit 1; }
echo "M06_PRE_PROVIDER_RESTART_PID=$new_pid"
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell am force-stop "$app"
adb shell am start -W -n "$app/.MainActivity"
sleep 3
adb shell am instrument -w -e class "$case_name" \
  -e m06_pre_provider_phase verify "$runner" | tee /tmp/m06-before-provider-verify.log
grep -Fq 'OK (1 test)' /tmp/m06-before-provider-verify.log
echo "M06_PRE_PROVIDER_KILL_RECOVERY_VERIFIED original hash/path, reconfirm, single move"
