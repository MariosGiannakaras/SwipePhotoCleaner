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
  adb shell am instrument -w -e class "$case_name" -e m06_revoke_phase "$name" "$runner" | tee "/tmp/m06-permission-$name.log" || return 1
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
adb shell rm -f /data/local/tmp/spc-revoke-diagnostic.png
if ! phase denied; then
  # Only synthetic pre-close diagnostics, not a second mutation or retry.
  PYTHONPATH=tools python3 - <<'DIAGNOSTIC' || true
import subprocess
from compact_visual_evidence import emit_compact
try:
    raw = subprocess.check_output(
        ["adb", "exec-out", "cat", "/data/local/tmp/spc-revoke-diagnostic.png"], timeout=15)
    emit_compact("M07_DIAGNOSTIC_REVOKED_REVIEW", raw, focused=True)
except (OSError, ValueError, subprocess.SubprocessError) as error:
    print("M07_REVOKED_REVIEW_DIAGNOSTIC_UNAVAILABLE:", error, flush=True)
DIAGNOSTIC
  exit 1
fi
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
phase restored
echo "M06_REAL_PERMISSION_REVOKE_REGRANT_VERIFIED three isolated AndroidJUnit phases"

# Additional original-content access revoke: leave normal photo access
# granted, use a fresh foreign GPS-bearing synthetic set and durable row.
# OS permission changes may kill the process, so each phase is independent.
adb logcat -c
adb shell pm grant "$app" android.permission.ACCESS_MEDIA_LOCATION
phase original_stage
adb shell am start -W -n "$app/.MainActivity"
original_pid="$(adb shell pidof "$app" | tr -d '\r')"
test -n "$original_pid"
adb shell pm revoke "$app" android.permission.ACCESS_MEDIA_LOCATION
adb shell am force-stop "$app"
test -z "$(adb shell "pidof '$app' || true" | tr -d '\r')"
phase original_denied
adb shell pm grant "$app" android.permission.ACCESS_MEDIA_LOCATION
phase original_restored
for name in ORIGINAL_STAGE ORIGINAL_DENIED ORIGINAL_RESTORED; do
  marker="M06_ORIGINAL_ACCESS_${name}_PASS"
  adb logcat -d -s SPC_ORIGINAL_REVOKE:I '*:S' | grep -F "$marker"
done
# Restore the optional grant to its original denied baseline.
adb shell pm revoke "$app" android.permission.ACCESS_MEDIA_LOCATION
adb shell am force-stop "$app"
echo "M06_ORIGINAL_ACCESS_REVOKE_REGRANT_VERIFIED original digest and durable pending row preserved"
