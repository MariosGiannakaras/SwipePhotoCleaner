#!/usr/bin/env bash
# Real Android 35 selected-media permission flow; only synthetic foreign JPEGs.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES || true
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
adb shell am force-stop "$app"
adb shell am instrument -w -e class "$app.data.SelectedPhotosDeviceTest" "$runner" | tee /tmp/m06-selected-photo-ui.log
grep -Fq "OK (1 test)" /tmp/m06-selected-photo-ui.log
echo "M06_REAL_SELECTED_PHOTOS_PASS one of two separate-UID synthetic JPEGs"
