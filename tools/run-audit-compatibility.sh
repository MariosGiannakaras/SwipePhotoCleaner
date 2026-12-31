#!/usr/bin/env bash
# Existing native provider/Home methods plus bounded real permission transitions.
# Only the disposable hosted emulator and synthetic JPEGs.
set -euo pipefail
api="${1:?expected API}"
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
# Additional independent API jobs never repeat the two integrated jobs.
case "${GITHUB_REF:-}:$api" in
    refs/heads/ci-emulator:30|refs/heads/ci-emulator:34|refs/heads/ci-audit-compat-extra:33|refs/heads/ci-audit-compat-extra:35) ;;
    *) exit 2 ;;
esac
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
if grep -Fxq -e "package:$app" -e "package:$app.test" -e "package:$app.m06fixture" <<< "$packages"; then
    echo "::error::Compatibility runner must have a fresh application baseline"
    exit 1
fi
adb install app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb install m06fixture/build/outputs/apk/debug/m06fixture-debug.apk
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
# Reuse the isolated permission method and durable separate-UID fixture.
# Each OS revoke may kill the app, so start a fresh instrumentation per phase.
access_class="$app.data.SelectedPhotosDeviceTest"
access_method=realUserSelectedOnlyOneForeignJpegIsVisible
phase() {
    local name="$1" marker trace
    adb logcat -c
    timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
        -e class "$access_class#$access_method" -e spc_compat_access_phase "$name" "$runner" |
        tr -d '\r' | tee "$out/access-$name.txt"
    python3 tools/check-d24-instrumentation.py "$out/access-$name.txt" "$access_class" "$access_method"
    marker="AUDIT_COMPAT_ACCESS_PHASE_PASS api=$api phase=$name"
    trace="$(adb logcat -d -v raw -s SPC_COMPAT_ACCESS:I '*:S' | tr -d '\r')"
    [[ "$(grep -Fxc "$marker" <<< "$trace" || true)" == 1 ]]
    printf '%s\n' "$marker"
}
if [[ "$api" == 30 ]]; then
    photo_permission=android.permission.READ_EXTERNAL_STORAGE
else
    photo_permission=android.permission.READ_MEDIA_IMAGES
    adb shell pm revoke "$app" android.permission.READ_MEDIA_VIDEO
    if (( api >= 34 )); then
        adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED
    fi
fi
adb shell pm grant "$app" "$photo_permission"
phase stage
adb shell am start -W -n "$app/.MainActivity"
test -n "$(adb shell pidof "$app" | tr -d '\r')"
adb shell pm revoke "$app" "$photo_permission"
if (( api >= 34 )); then
    adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED
fi
adb shell am force-stop "$app"
phase denied
if (( api >= 34 )); then
    # Deliberately empty selected scope, not a real picker selection.
    adb shell pm grant "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED
    phase limited-empty
    adb shell pm revoke "$app" android.permission.READ_MEDIA_VISUAL_USER_SELECTED
fi
adb shell pm grant "$app" "$photo_permission"
phase restored
echo "AUDIT_COMPAT_ACCESS_COMPLETE api=$api phases=$(if (( api >= 34 )); then echo 4; else echo 3; fi)"
echo "AUDIT_COMPAT_COMPLETE api=$api methods=4"
