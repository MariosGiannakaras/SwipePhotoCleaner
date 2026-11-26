#!/usr/bin/env bash
# Real Android 35 selected-media permission flow; only synthetic foreign JPEGs.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES || true
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
adb shell am force-stop "$app"
# Keep runner results and on-device diagnostics even when instrumentation
# fails; the normal APK and test suite remain an immutable CI input.
adb logcat -c
set +e
adb shell am instrument -w -e class "$app.data.SelectedPhotosDeviceTest" "$runner" | tee /tmp/m06-selected-photo-ui.log
instrument_result="${PIPESTATUS[0]}"
set -e
if [[ "$instrument_result" -ne 0 ]] || ! grep -Fq "OK (1 test)" /tmp/m06-selected-photo-ui.log; then
  echo "::error::M06 native selected-photo verification failed"
  adb logcat -d -s M06_PARTIAL:I '*:S' | grep -E "M06_SELECTED|PNG_CHUNK" || true
  exit 1
fi
grep -Fq "A11_REAL_LIMITED_EXECUTOR_REJECTED" /tmp/m06-selected-photo-ui.log
echo "M06_REAL_SELECTED_PHOTOS_PASS one of two separate-UID synthetic JPEGs; A11 limited move rejected"
