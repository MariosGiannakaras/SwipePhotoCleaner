#!/usr/bin/env bash
# Disposable CI Android35: physically revoke/regrant runtime gallery permission
# while one separate-UID synthetic photo is held as a Room pending decision.
# Not a revocation *inside* the system write-consent dialog.
set -euo pipefail
app="com.marios.swipephotocleaner"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
case_name="$app.data.SelectedPhotosDeviceTest#realUserSelectedOnlyOneForeignJpegIsVisible"
phase() {
  local name="$1"
  adb shell am instrument -w -e class "$case_name" -e m06_revoke_phase "$name" "$runner" | tee "/tmp/m06-permission-$name.log"
  grep -Fq "OK (1 test)" "/tmp/m06-permission-$name.log"
}
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
phase stage
# Instrumentation may end the target app process. Launch the *real* app
# with full access before revoking so an actual foreground permission change
# takes place; do not simulate revocation via an internal ViewModel flag.
adb shell am start -W -n "$app/.MainActivity"
active_pid="$(adb shell pidof "$app" | tr -d '\r' || true)"
if [[ -z "$active_pid" ]]; then
  echo "::error::No foreground organizer process before real permission revoke"
  exit 1
fi
echo "M06_REVOKE_FOREGROUND_BEFORE pid=$active_pid"
adb shell pm revoke "$app" android.permission.READ_MEDIA_IMAGES
adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
echo "M06_REVOKE_OS_PERMISSION_REVOKED pid_was=$active_pid"
phase denied
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
phase restored
echo "M06_REAL_PERMISSION_REVOKE_REGRANT_VERIFIED three isolated AndroidJUnit phases"
