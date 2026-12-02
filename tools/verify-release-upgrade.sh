#!/usr/bin/env bash
# Post-audit, disposable actual Android 17 emulator only.
set -euo pipefail
: "${RUNNER_TEMP:?Missing runner temp}"
app=com.marios.swipephotocleaner
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
stage_test="$app.data.ReleaseUpgradeLegacyStageTest#stageLegacyPairAndPendingPhoto"
verify_test="$app.data.ReleaseUpgradeDeviceTest#signedUpgradePreservesPairAndPendingPhoto"
dir="$RUNNER_TEMP/spc-release"
[[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]]

fail() { echo "::error::Release upgrade: $*" >&2; exit 1; }

phase() {
  local phase="$1" method="$2" marker="$3" log="$RUNNER_TEMP/spc-release-$1.log" trace
  adb shell am instrument -w -e class "$method" -e spc_release_upgrade "$phase" "$runner" | tr -d '\r' | tee "$log"
  [[ "$(grep -Fxc 'OK (1 test)' "$log" || true)" == 1 ]] || fail "$phase did not pass exactly one JUnit test"
  if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|Process crashed' "$log"; then
    fail "$phase reported an instrumentation failure"
  fi
  trace="$(adb logcat -d -v raw -s 'SPC_RELEASE_UPGRADE:I' '*:S' | tr -d '\r')"
  printf '%s\n' "$trace"
  [[ "$(grep -Fxc "$marker" <<< "$trace" || true)" == 1 ]] || fail "$phase missing unique on-device assertion marker"
}
launch_count=0
await_home() {
  local code="$1" attempt path tree heading
  # The distributed baseline and the new sorting setup heading differ.
  # Each must mount its exact Home only after Room state is loaded.
  if [[ "$code" == 8 ]]; then heading="Folder pairs"; else heading="Folder sorting"; fi
  for attempt in 1 2 3 4 5; do
    path="/sdcard/spc-release-ui-$launch_count-$attempt.xml"
    if timeout 15s adb shell uiautomator dump "$path" &&
       tree="$(timeout 10s adb shell cat "$path")"; then
      if [[ "$tree" == *'text="SwipePhotoCleaner"'* && "$tree" == *"text=\"$heading\""* ]]; then
        echo "RELEASE_HOME_READY version=$code launch=$launch_count"
        return 0
      fi
    fi
    sleep 2
  done
  fail "Home with loaded data did not become ready for version $code"
}
launch() {
  local code="$1" package_state result pids
  launch_count=$((launch_count+1))
  package_state="$(adb shell dumpsys package "$app" | tr -d '\r')"
  grep -Eq "versionCode=$code([[:space:]]|$)" <<< "$package_state" || fail "Expected versionCode=$code"
  result="$(adb shell am start -W -n "$app/.MainActivity" | tr -d '\r')"
  printf '%s\n' "$result"
  grep -Fq "Status: ok" <<< "$result" || fail "Launch failed for version $code"
  sleep 2
  pids="$(adb shell pidof "$app" | tr -d '\r')"
  [[ -n "$pids" ]] || fail "App not running after launch $code"
  await_home "$code"
}
stop_legacy() {
  local pids
  adb shell am force-stop "$app"
  # Normalize pidof's legitimate no-process result on the device, not a
  # transport failure on the host. Do not install over a running process.
  pids="$(adb shell "pidof '$app'; status=\$?; [ \"\$status\" -eq 0 ] || [ \"\$status\" -eq 1 ]" | tr -d '\r')"
  [[ -z "$pids" ]] || fail "Legacy app still running after force-stop"
}

adb install "$dir/SwipePhotoCleaner-0.1.7.apk"
adb install "$dir/instrumentation.apk"
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
launch 8
phase stage "$stage_test" "RELEASE_UPGRADE_STAGE_PASS version=8 schema=13 fixture=committed"
stop_legacy
# No uninstall, clear-data, downgrade, debug signature or replacement signing key.
adb install -r "$dir/SwipePhotoCleaner-0.1.8.apk"
launch 9
phase verify "$verify_test" "RELEASE_UPGRADE_VERIFY_PASS version=9 fixture=preserved"
launch 9
echo "RELEASE_INSTALL_UPGRADE_PASS actual distributed signed version 8 -> 9; saved pair, queued photo and unchanged synthetic bytes"
