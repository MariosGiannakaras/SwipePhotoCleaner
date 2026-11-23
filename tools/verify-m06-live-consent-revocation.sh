#!/usr/bin/env bash
# CI-only Android 35 live system consent/revocation on a synthetic other-UID JPEG.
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
  if adb logcat -d -s M06_LIVE_CONSENT:I '*:S' | grep -Fq 'M06_LIVE_CONSENT_DIALOG_VISIBLE'; then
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
before="$(adb shell pidof "$app" | tr -d '\r' || true)"
[[ -n "$before" ]] || { echo "::error::Consent target process absent before OS revoke"; exit 1; }
echo "M06_LIVE_CONSENT_DIALOG_CONFIRMED pid=$before"

# Real OS revoke while the system modal was left open. The test does NOT click
# the positive action or manufacture an Activity.RESULT_OK.
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
echo "M06_LIVE_CONSENT_OS_REVOKED while_write_consent_visible"

# If this Android image does not kill the target automatically, stop it only
# after the revoke, to run the two independent post-state validations.
adb shell am force-stop "$app" || true
wait "$stage_pid" || true

phase() {
  local name="$1"
  adb shell am instrument -w -e class "$case_name" \
    -e m06_live_consent_phase "$name" "$runner" | tee "/tmp/m06-live-consent-$name.log"
  grep -Fq 'OK (1 test)' "/tmp/m06-live-consent-$name.log"
}
phase denied
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
phase restored
echo "M06_LIVE_CONSENT_REVOKE_PASS real OS modal open, no approval, durable Room and original JPEG"
