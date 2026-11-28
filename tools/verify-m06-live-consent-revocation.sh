#!/usr/bin/env bash
# CI-only Android live system consent/revocation on a synthetic other-UID JPEG.
# Never distribute APKs or touch user photos.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
case_name="$app.data.SelectedPhotosDeviceTest#realUserSelectedOnlyOneForeignJpegIsVisible"
stage_log=/tmp/m06-live-consent-stage.log
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell am force-stop "$app"
adb logcat -c

# The stage instrumentation intentionally stays inside an actual Android
# createWriteRequest sheet. OS revocation may terminate its process, so its
# JUnit result is NOT an assertion of a successful normal stage completion.
adb shell am instrument -w -e class "$case_name" \
  -e m06_live_consent_phase stage "$runner" >"$stage_log" 2>&1 &
stage_pid=$!
ready=0
for attempt in $(seq 1 90); do
  if tagged="$(adb logcat -d -s M06_LIVE_CONSENT:I '*:S')" &&
     grep -Fq 'M06_LIVE_CONSENT_DIALOG_VISIBLE' <<<"$tagged"; then
    ready=1
    break
  fi
  if ! kill -0 "$stage_pid" 2>/dev/null; then
    echo "::error::Stage instrumentation exited before the Android dialog was observed"
    cat "$stage_log"
    exit 1
  fi
  sleep 0.3
done
if [[ "$ready" -ne 1 ]]; then
  echo "::error::Actual system write-consent sheet was not observed"
  cat "$stage_log"
  adb shell am force-stop "$app" || true
  exit 1
fi
before="$(adb shell pidof "$app" | tr -d '\r')"
[[ -n "$before" ]] || { echo "::error::Consent target process absent before OS revoke"; exit 1; }
echo "M06_LIVE_CONSENT_DIALOG_CONFIRMED pid=$before"

# Real OS revoke while the system modal was left open. The test does NOT click
# the positive action or manufacture an Activity.RESULT_OK.
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
echo "M06_LIVE_CONSENT_OS_REVOKED while_write_consent_visible"

# Revocation can asynchronously kill the target process. Do not race that
# teardown with a fresh instrumentation invocation. Require five consecutive
# quiet samples with the expected full/selected permissions before starting.
# A failure in either verification phase must NEVER be retried or accepted.
diagnostics() {
  echo "::group::Live consent failure diagnostics"
  tail -n 40 "$stage_log" || true
  adb shell dumpsys package "$app" | grep -E 'READ_MEDIA_(IMAGES|VISUAL_USER_SELECTED):' || true
  adb logcat -d -b crash -t 100 || true
  adb logcat -d -t 200 -s AndroidRuntime:E ActivityManager:W M06_LIVE_CONSENT:I '*:S' || true
  echo "::endgroup::"
}

quiesce() {
  local name="$1" expected="$2" quiet=0 pids grants
  if ! adb shell am force-stop "$app"; then
    diagnostics
    return 1
  fi
  for attempt in $(seq 1 20); do
    # An absent pid is normal; transport errors are not. The remote shell
    # handles pidof's no-process exit status, not the host adb exit status.
    if ! pids="$(adb shell "pidof '$app' || true")" ||
       ! grants="$(adb shell dumpsys package "$app")"; then
      echo "::error::Unable to observe target state before $name"
      diagnostics
      return 1
    fi
    if [[ -z "${pids//[[:space:]]/}" ]] &&
       grep -Eq "^[[:space:]]*android.permission.READ_MEDIA_IMAGES: granted=$expected([,[:space:]]|$)" <<<"$grants" &&
       { [[ "$expected" == true ]] ||
         grep -Eq '^[[:space:]]*android.permission.READ_MEDIA_VISUAL_USER_SELECTED: granted=false([,[:space:]]|$)' <<<"$grants"; }; then
      quiet=$((quiet + 1))
      if [[ "$quiet" -ge 5 ]]; then
        echo "M06_LIVE_CONSENT_QUIESCENT phase=$name samples=$quiet"
        return 0
      fi
    else
      quiet=0
    fi
    sleep 1
  done
  echo "::error::Process/permission state did not settle before $name"
  diagnostics
  return 1
}

# Even if this Android image does not terminate the target automatically,
# stop it only after the actual modal-time revoke. Join the old host command
# before observing quiescence; its intentional termination is not a JUnit pass.
adb shell am force-stop "$app"
wait "$stage_pid" || true
quiesce denied false

phase() {
  local name="$1" marker="$2" log="/tmp/m06-live-consent-$1.log" tagged
  if ! adb shell am instrument -w -e class "$case_name" \
    -e m06_live_consent_phase "$name" "$runner" | tee "$log"; then
    echo "::error::Live consent $name instrumentation command failed"
    diagnostics
    return 1
  fi
  if ! grep -Fxq 'OK (1 test)' <(tr -d '\r' < "$log") ||
     ! tagged="$(adb logcat -d -s M06_LIVE_CONSENT:I '*:S')" ||
     ! grep -Fq "$marker" <<<"$tagged"; then
    echo "::error::Live consent $name missing successful JUnit result or assertion marker"
    diagnostics
    return 1
  fi
  echo "$marker"
}
phase denied M06_LIVE_CONSENT_DENIED_VERIFIED
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
quiesce restored true
phase restored M06_LIVE_CONSENT_RESTORED_VERIFIED
echo "M06_LIVE_CONSENT_REVOKE_PASS real OS modal open, no approval, durable Room and original JPEG"
