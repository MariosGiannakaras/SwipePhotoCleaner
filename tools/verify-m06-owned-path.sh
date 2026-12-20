#!/usr/bin/env bash
# Disposable CI-only synthetic Android/media ownership move and real AppOp
# revocation. Never revoke from inside target instrumentation: the OS may kill
# the whole UID. Every stage must independently complete and attest its result.
set -euo pipefail
app=com.marios.swipephotocleaner
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
case_name="$app.data.MediaStoreDeviceTest#thirdPartyOwnedMediaRequiresSystemWriteConsentAndPreservesBytes"
phase() {
  local name="$1" marker="$2" log="/tmp/spc-owned-path-$1.log" tagged
  timeout --signal=TERM --kill-after=15s 4m adb shell am instrument -w -e class "$case_name" \
      -e spc_owned_path_phase "$name" "$runner" | tr -d '\r' | tee "$log"
  [[ "$(grep -Fxc 'OK (1 test)' "$log" || true)" == 1 ]]
  if grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|Process crashed' "$log"; then return 1; fi
  tagged="$(adb logcat -d -v raw -s SPC_OWNED_PATH:I '*:S' | tr -d '\r')"
  [[ "$(grep -Fxc "$marker" <<< "$tagged" || true)" == 1 ]]
}
quiesce() {
  local quiet=0 pids
  adb shell am force-stop "$app"
  for attempt in $(seq 1 20); do
    pids="$(adb shell "pidof '$app' || true")"
    if [[ -z "${pids//[[:space:]]/}" ]]; then
      quiet=$((quiet + 1))
      if [[ "$quiet" -ge 5 ]]; then return 0; fi
    else
      quiet=0
    fi
    sleep 1
  done
  echo "::error::Target process did not settle after storage AppOp transition"
  return 1
}
# The preceding recovery stages installed the exact candidate and fixture.
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell appops set --uid "$app" MANAGE_EXTERNAL_STORAGE default
quiesce
adb logcat -c
phase stage SPC_OWNED_PATH_STAGE_PASS
adb shell appops set --uid "$app" MANAGE_EXTERNAL_STORAGE allow
quiesce
phase granted SPC_OWNED_PATH_GRANTED_PASS
# Start the actual app first so the revocation applies to a live target UID.
adb shell am start -W -n "$app/.MainActivity"
before="$(adb shell pidof "$app" | tr -d '\r')"
test -n "$before"
echo "SPC_OWNED_PATH_REVOKE_LIVE pid=$before"
adb shell appops set --uid "$app" MANAGE_EXTERNAL_STORAGE default
quiesce
phase revoked SPC_OWNED_PATH_REVOKED_PASS
echo "SPC_OWNED_PATH_OFF_ON_REVOKED_PASS three independent real-Android phases"
