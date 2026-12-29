#!/usr/bin/env bash
# Audit-only: a fresh hosted emulator, unchanged A05 test, no personal media.
set -euo pipefail
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REF:-}" = refs/heads/ci-audit-perf
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
adb shell getprop ro.build.fingerprint
# The emulator-runner launch log already identifies the executable and version.
# Do not launch a second QEMU process outside its configured library environment.
free -m
app=com.marios.swipephotocleaner
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
method="$app.data.MediaPerformanceDeviceTest#boundedProviderScanThumbnailAndVerifiedMoveCosts"
out="$(mktemp -d "$RUNNER_TEMP/a05-matched.XXXXXXXX")"
log_pid=""
cleanup() {
  local result=$?
  if [[ -n "$log_pid" ]]; then
    kill "$log_pid" 2>/dev/null || true
    wait "$log_pid" 2>/dev/null || true
  fi
  if (( result != 0 )); then
    echo "A05_MATCHED_FAILURE_DIAGNOSTICS result=$result"
    timeout 15s adb logcat -b crash -d -v threadtime -t 120 || true
    timeout 15s adb shell dumpsys activity exit-info "$app" | head -n 100 || true
    if [[ -n "${i:-}" && -f "$out/$i.trace" ]]; then
      tail -n 100 "$out/$i.trace" || true
    fi
  fi
  exit "$result"
}
trap cleanup EXIT
python3 tools/check-emulator-display.py --fixture-apk audit-candidate/m06fixture/build/outputs/apk/debug/m06fixture-debug.apk
i=0
for arm in A B B A B A A B; do
  i=$((i+1))
  tree=audit-baseline
  [[ "$arm" != B ]] || tree=audit-candidate
  for pkg in "$app.test" "$app"; do
    if adb shell pm list packages "$pkg" | tr -d '\r' | grep -Fxq "package:$pkg"; then
      adb uninstall "$pkg"
    fi
    if adb shell pm list packages "$pkg" | tr -d '\r' | grep -Fxq "package:$pkg"; then
      echo "::error::Previous package still installed"
      exit 1
    fi
  done
  echo "A05_MATCHED_START trial=$i arm=$arm sha=$(git -C "$tree" rev-parse HEAD)"
  adb install "$tree/app/build/outputs/apk/debug/app-debug.apk"
  adb install -t "$tree/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
  adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
  adb shell pm grant "$app" android.permission.ACCESS_MEDIA_LOCATION
  adb shell pm list instrumentation | tr -d '\r' | grep -Fx "instrumentation:$runner (target=$app)"
  adb logcat -c
  adb logcat -v brief -s SPC_A05_PERF:I SPC_D24_PROBE:I SPC_DATE_REPAIR_FIXTURE:I AndroidRuntime:E libc:F DEBUG:E ActivityManager:I lmkd:I > "$out/$i.trace" 2>&1 &
  log_pid=$!
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r -e class "$method" "$runner" | tr -d '\r' | tee "$out/$i.instrument"
  kill "$log_pid" 2>/dev/null || true
  wait "$log_pid" 2>/dev/null || true
  log_pid=""
  adb logcat -d -v brief -s SPC_A05_PERF:I SPC_D24_PROBE:I SPC_DATE_REPAIR_FIXTURE:I > "$out/$i.buffer"
  python3 "$tree/tools/check-d24-instrumentation.py" "$out/$i.instrument" "${method%#*}" "${method#*#}"
  python3 "$tree/tools/check-d24-owned-trace.py" both "$out/$i.buffer"
  python3 tools/audit-a05-metrics.py --trial "$i" "$arm" "$out/$i.instrument" "$out/$i.buffer" | tee "$out/$i.json"
  adb uninstall "$app.test"
  adb uninstall "$app"
done
python3 tools/audit-a05-metrics.py --summary "$out"
