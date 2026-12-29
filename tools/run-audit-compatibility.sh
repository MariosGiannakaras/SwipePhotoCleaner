#!/usr/bin/env bash
# Four existing native methods on representative older Android versions.
# Only the disposable hosted emulator and app-owned synthetic JPEGs.
set -euo pipefail
api="${1:?expected API}"
case "$api" in 30|34) ;; *) exit 2 ;; esac
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REF:-}" = refs/heads/ci-emulator
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = "$api"
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
adb shell getprop ro.build.fingerprint
app=com.marios.swipephotocleaner
klass="$app.data.MediaStoreDeviceTest"
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
out="$(mktemp -d "$RUNNER_TEMP/spc-compat.XXXXXXXX")"
trap 'result=$?; if (( result != 0 )); then timeout 15s adb logcat -b crash -d -v threadtime -t 100 || true; timeout 15s adb shell dumpsys activity exit-info "$app" | head -n 80 || true; fi; rm -rf "$out"; exit "$result"' EXIT
packages="$(adb shell pm list packages "$app" | tr -d '\r')"
if grep -Fxq -e "package:$app" -e "package:$app.test" <<< "$packages"; then
    echo "::error::Compatibility runner must have a fresh application baseline"
    exit 1
fi
adb install app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list instrumentation | tr -d '\r' | grep -Fx "instrumentation:$runner (target=$app)"
methods=(
    realHomeHeaderIsBelowAndroidStatusBarInset
    realMediaProviderMovesOwnedJpegWithoutRewritingBytes
    realProviderCollisionPreservesExistingImageAndRenamesOnlyIncoming
    externallyMovedSourceIsRejectedWithoutDamagingOtherImages
)
for method in "${methods[@]}"; do
    echo "AUDIT_COMPAT_START api=$api method=$method"
    timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r -e class "$klass#$method" "$runner" | tr -d '\r' | tee "$out/$method.txt"
    python3 tools/check-d24-instrumentation.py "$out/$method.txt" "$klass" "$method"
    echo "AUDIT_COMPAT_METHOD_PASS api=$api method=$method"
done
echo "AUDIT_COMPAT_COMPLETE api=$api methods=4"
