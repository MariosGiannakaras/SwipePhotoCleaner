#!/usr/bin/env bash
# CI-only Android 35 synthetic-media process restart checkpoint; no release APK.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
case_name="$app.data.MediaStoreDeviceTest#approvedSubsetAfterReopeningDiskQueueLeavesThirdPhotoPending"

# The previous connected test suite may have uninstalled the target app.
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell am instrument -w -e class "$case_name" \
  -e m06_three_photo_restart_phase stage "$runner" | tee /tmp/m06-three-photo-stage.log
grep -Fq "OK (1 test)" /tmp/m06-three-photo-stage.log
grep -Fq "M06_THREE_PHOTO_RESTART_STAGE_READY" /tmp/m06-three-photo-stage.log

# This is a real Android process restart, not merely reopening a Room handle.
adb shell am start -W -n "$app/.MainActivity"
before="$(adb shell pidof "$app" | tr -d '\r' || true)"
[[ -n "$before" ]] || { echo "::error::No foreground PID before kill"; exit 1; }
adb shell am force-stop "$app"
after="$(adb shell pidof "$app" | tr -d '\r' || true)"
[[ -z "$after" ]] || { echo "::error::OS force-stop failed: $after"; exit 1; }
echo "M06_THREE_PHOTO_RESTART_FORCESTOP_CONFIRMED old_pid=$before"
adb shell am start -W -n "$app/.MainActivity"
new_pid="$(adb shell pidof "$app" | tr -d '\r' || true)"
[[ -n "$new_pid" ]] || { echo "::error::MainActivity failed to restart"; exit 1; }
echo "M06_THREE_PHOTO_RESTART_FOREGROUND new_pid=$new_pid"

adb shell am instrument -w -e class "$case_name" \
  -e m06_three_photo_restart_phase verify "$runner" | tee /tmp/m06-three-photo-verify.log
grep -Fq "OK (1 test)" /tmp/m06-three-photo-verify.log
grep -Fq "M06_THREE_PHOTO_RESTART_VERIFIED" /tmp/m06-three-photo-verify.log
echo "M06_THREE_PHOTO_RESTART_PASS synthetic three-photo queue, two moves, EXIF and original bytes"
