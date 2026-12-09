#!/usr/bin/env bash
# Real Android selected-media permission flow; only synthetic foreign JPEGs.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
case_name="$app.data.SelectedPhotosDeviceTest#realUserSelectedOnlyOneForeignJpegIsVisible"
instrument_log=/tmp/m06-selected-photo-ui.log
device_log=/tmp/m06-selected-photo-logcat.log
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES || true
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
# Prior recovery scenarios may have set denial flags. Reset permission
# request history only on this disposable test package; never grant access.
for permission in android.permission.READ_MEDIA_IMAGES android.permission.READ_MEDIA_VISUAL_USER_SELECTED; do
  adb shell pm clear-permission-flags "$app" "$permission" user-set user-fixed
done
# A runtime permission revocation may kill the target process. Perform it
# before the standalone instrumentation, not from inside its test method.
adb shell pm revoke "$app" android.permission.POST_NOTIFICATIONS
adb shell am force-stop "$app"
# Clear old evidence before this independent invocation. Android redirects
# System.out.println to the System.out logcat tag, not am instrument stdout.
adb logcat -c
set +e
adb shell am instrument -w -e class "$case_name" "$runner" | tee "$instrument_log"
instrument_result="${PIPESTATUS[0]}"
set -e
if ! adb logcat -d -v raw -s System.out:I M06_PARTIAL:I '*:S' > "$device_log"; then
  echo "::error::Cannot retrieve selected-photo instrumentation diagnostics"
  exit 1
fi
if [[ "$instrument_result" -ne 0 ]] || ! grep -Fq "OK (1 test)" "$instrument_log"; then
  echo "::error::M06 native selected-photo verification failed"
  grep -E "M06_SELECTED|M06_REAL_SELECTED|A11_REAL_LIMITED|PNG_CHUNK" "$device_log" || true
  exit 1
fi
for marker in "A11_REAL_LIMITED_EXECUTOR_REJECTED" "M06_REAL_SELECTED_SCOPE_PASS one of two foreign JPEGs visible" "SPC_NOTIFICATION_DENIED_OPERATION_PASS"; do
  if ! grep -Fq "$marker" "$instrument_log" "$device_log"; then
    echo "::error::M06 native selected-photo evidence marker missing: $marker (JUnit passed)"
    grep -E "M06_SELECTED|M06_REAL_SELECTED|A11_REAL_LIMITED|PNG_CHUNK" "$device_log" || true
    exit 1
  fi
  printf 'Verified native instrumentation marker: %s\n' "$marker"
done
echo "M06_REAL_SELECTED_PHOTOS_PASS one of two separate-UID synthetic JPEGs; A11 limited move rejected"
