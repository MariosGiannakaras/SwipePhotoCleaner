#!/usr/bin/env bash
# Post-audit, disposable actual Android 17 emulator only.
set -euo pipefail
: "${RUNNER_TEMP:?Missing runner temp}"
app=com.marios.swipephotocleaner
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
test="$app.data.ReleaseUpgradeDeviceTest#signedUpgradePreservesPairAndPendingPhoto"
dir="$RUNNER_TEMP/spc-release"
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]]

phase() {
  local phase="$1" log="$RUNNER_TEMP/spc-release-$1.log"
  adb shell am instrument -w -e class "$test" -e spc_release_upgrade "$phase" "$runner" | tee "$log"
  grep -Fq "OK (1 test)" "$log"
}
launch() {
  local code="$1" package_state result
  package_state="$(adb shell dumpsys package "$app" | tr -d '\r')"
  grep -Eq "versionCode=$code([[:space:]]|$)" <<< "$package_state"
  result="$(adb shell am start -W -n "$app/.MainActivity" | tr -d '\r')"
  printf '%s\n' "$result"
  grep -Fq "Status: ok" <<< "$result"
  sleep 2
  [[ -n "$(adb shell pidof "$app" | tr -d '\r')" ]]
}

adb install "$dir/SwipePhotoCleaner-0.1.2.apk"
adb install "$dir/instrumentation.apk"
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
launch 3
phase stage
adb shell am force-stop "$app"
[[ -z "$(adb shell pidof "$app" | tr -d '\r' || true)" ]]
# No uninstall, clear-data, downgrade, debug signature or replacement signing key.
adb install -r "$dir/SwipePhotoCleaner-0.1.3.apk"
launch 4
phase verify
launch 4
echo "RELEASE_INSTALL_UPGRADE_PASS actual distributed signed version 3 -> 4; saved pair, queued photo and unchanged synthetic bytes"
