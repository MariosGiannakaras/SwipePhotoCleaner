#!/usr/bin/env bash
# One lane per disposable emulator; each owns its own stage ledger.
# Run only with the approved CI debug-APK exception, never upload APKs.
set -euo pipefail
lane="${1:-}"
case "$lane" in
    audit-accessibility|audit-timeout|audit-performance) exec bash tools/run-audit-residual.sh "$lane" ;;
    connected|connected-extra|recovery|motion|viewport) ;;
    *) echo "::error::Unknown emulator lane: $lane"; exit 2 ;;
esac
printf '%s\n' 'boot:START' > "$RUNNER_TEMP/spc-emulator-stages.txt"
# Verify the selected emulator reports the same major API as the app target.
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
adb shell getprop ro.build.version.release
adb shell getprop ro.build.fingerprint
# API/adb readiness alone did not catch #164's black content and dropped input.
# Require an independent actual display/touch round trip on every lane first.
test -s m06fixture/build/outputs/apk/debug/m06fixture-debug.apk
# Let the stock launcher acquire a stable window before even installing the
# fixture; the package manager must not compete with first-window boot.
python3 tools/check-emulator-display.py --fixture-apk m06fixture/build/outputs/apk/debug/m06fixture-debug.apk
printf '%s\n' 'boot:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
if [[ "$lane" == connected || "$lane" == connected-extra ]]; then
    printf '%s\n' 'connected:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    test -s app/build/outputs/apk/debug/app-debug.apk
    test -s app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    # Preserve the original test failure code and any captured visual evidence.
    bash tools/run-m07-connected.sh "$lane"
    printf '%s\n' 'connected:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    printf '%s\n' 'screenshots:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    python3 tools/log-m07-device-screens.py --shard "$lane"
    printf '%s\n' 'screenshots:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
elif [[ "$lane" == motion ]]; then
    # Fresh low-pixel-load AVD, exact dp geometry; no parallel full-size screenshots.
    printf '%s\n' 'calibration:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    python3 tools/verify-swipe-motion.py calibrate
    printf '%s\n' 'calibration:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    test -s app/build/outputs/apk/debug/app-debug.apk
    test -s app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    app="com.marios.swipephotocleaner"
    if [[ "${GITHUB_REF:-}" == refs/heads/ci-audit-residual ]]; then
        # The localized G-UX-07 label delta needs actual swipe motion only.
        # Fresh calibrated motion AVD + exact existing physical recorder;
        # no unrelated cold-launch rerun and no direct am instrument bypass.
        packages="$(adb shell pm list packages "$app" | tr -d '\r')"
        if grep -Fxq -e "package:$app" -e "package:$app.test" <<< "$packages"; then
            echo "::error::Residual motion baseline not clean"
            exit 1
        fi
        printf '%s\n' 'connected:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
        bash tools/run-m07-connected.sh motion
        printf '%s\n' 'connected:PASS' 'screenshots:START' 'screenshots:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
        echo "AUDIT_RESIDUAL_PHYSICAL_SWIPE_COMPLETE"
        exit 0
    fi
    animation_scales() {
        for key in window_animation_scale transition_animation_scale animator_duration_scale; do
            value="$(adb shell settings get global "$key" | tr -d '\r')" || return 1
            printf '%s=%s\n' "$key" "$value"
        done
    }
    # Separate launch ledger keeps the two genuine motion observations
    # independently reportable. Never retry a failed launch or swipe.
    printf '%s\n' 'launch:START' > "$RUNNER_TEMP/spc-motion-launch-stages.txt"
    before_scales="$(animation_scales)"
    adb install app/build/outputs/apk/debug/app-debug.apk
    launch_result=0
    export SPC_LAUNCH_RECORDER_CLEAN="$RUNNER_TEMP/spc-launch-recorder-clean"
    rm -f "$SPC_LAUNCH_RECORDER_CLEAN"
    python3 tools/verify-launch-motion.py || launch_result=$?
    echo "M07_INDEPENDENT_LAUNCH_CAPTURE_EXIT=$launch_result"
    adb uninstall "$app"
    installed_packages="$(adb shell pm list packages "$app" | tr -d '\r')"
    if grep -Fxq "package:$app" <<< "$installed_packages"; then
        echo "::error::Motion launch app remained installed; swipe baseline not clean"
        exit 1
    fi
    after_scales="$(animation_scales)"
    test "$before_scales" = "$after_scales"
    # Do not let a failed/unknown screenrecord stop contaminate swipe.
    test -f "$SPC_LAUNCH_RECORDER_CLEAN"
    echo "M07_INDEPENDENT_LAUNCH_CLEAN_BASELINE=PASS"
    if [[ "$launch_result" == 0 ]]; then
        printf '%s\n' 'launch:PASS' >> "$RUNNER_TEMP/spc-motion-launch-stages.txt"
    fi
    printf '%s\n' 'connected:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    bash tools/run-m07-connected.sh "$lane"
    printf '%s\n' 'connected:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Both swipe directions already required actual recorder PASS in the native test.
    printf '%s\n' 'screenshots:START' 'screenshots:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    if [[ "$launch_result" != 0 ]]; then
        echo "::error::Independent actual cold launch verification failed ($launch_result)"
        exit "$launch_result"
    fi
elif [[ "$lane" == viewport ]]; then
    printf '%s\n' 'viewport:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    python3 tools/capture-photo-viewport.py "$RUNNER_TEMP/spc-viewport-baseline/SwipePhotoCleaner-0.1.25.apk" \
        app/build/outputs/apk/debug/app-debug.apk "$RUNNER_TEMP/spc-viewport-captures" \
        --profile "${SPC_VIEWPORT_PROFILE:?Missing required viewport profile}"
    printf '%s\n' 'viewport:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Arm only after all native matrix evidence is complete. The pinned
    # action still performs normal adb emu kill; no test is interrupted.
    python3 tools/viewport-teardown-watchdog.py
else
    printf '%s\n' 'prepare:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # No app or media was installed on the fresh full-resolution recovery runner.
    test -s app/build/outputs/apk/debug/app-debug.apk
    test -s app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
    installed_packages="$(adb shell pm list packages com.marios.swipephotocleaner | tr -d '\r')"
    if grep -Fxq 'package:com.marios.swipephotocleaner' <<< "$installed_packages"; then
        echo "::error::Recovery baseline not clean"
        exit 1
    fi
    printf '%s\n' 'prepare:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Two additional standalone synthetic test phases in this emulator:
    # stage an in-flight Room journal, kill a live app PID externally,
    # relaunch production MainActivity, then verify reconciliation.
    printf '%s\n' 'force_stop:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    bash tools/verify-m06-force-stop.sh
    printf '%s\n' 'force_stop:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Three EXIF-bearing synthetic photos survive a real OS process
    # force-stop and fresh MainActivity; move two, keep one queued.
    printf '%s\n' 'three_photo:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    bash tools/verify-m06-three-photo-restart.sh
    printf '%s\n' 'three_photo:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Actual process kill at a durable pre-MediaStore.update boundary.
    printf '%s\n' 'pre_provider:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    bash tools/verify-m06-before-provider-update.sh
    printf '%s\n' 'pre_provider:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Two truly user-selected foreign JPEGs; system UI grants only one.
    # Excluded from the connected suite; fail on scope leakage.
    printf '%s\n' 'selected:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    bash tools/verify-m06-selected-photos.sh
    printf '%s\n' 'selected:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Real Android full-media permission revoked after a durable
    # foreign-UID pending decision, then restored in independent
    # instrumentation sessions. No user photos or release APKs.
    printf '%s\n' 'revoke:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    bash tools/verify-m06-permission-revocation.sh
    # Special all-files access is UID-scoped and revocation may kill the app.
    # Keep this probe inside the same disposable recovery lane, but isolate
    # each instrumentation invocation from the real OS AppOp transition.
    bash tools/verify-m06-owned-path.sh
    printf '%s\n' 'revoke:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    # Revoke actual OS photo permission while foreign write consent
    # remains visibly open; then independently verify denial/restoration.
    printf '%s\n' 'live_revoke:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    bash tools/verify-m06-live-consent-revocation.sh
    printf '%s\n' 'live_revoke:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    printf '%s\n' 'screenshots:START' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
    adb install -r app/build/outputs/apk/debug/app-debug.apk
    adb shell pm revoke com.marios.swipephotocleaner android.permission.READ_MEDIA_IMAGES || true
    adb shell pm revoke com.marios.swipephotocleaner android.permission.READ_MEDIA_VIDEO || true
    adb shell pm revoke com.marios.swipephotocleaner android.permission.READ_MEDIA_VISUAL_USER_SELECTED || true
    adb shell am force-stop com.marios.swipephotocleaner || true
    adb shell am start -n com.marios.swipephotocleaner/.MainActivity
    python3 tools/capture-m06-screen.py DENIED /tmp/swipe-m06-denied.png
    # Emulate user-selected (partial) access by granting only the
    # API 34+ permission. This validates the limited-access UI banner,
    # not the selection-specific MediaStore filtering semantics.
    adb shell pm grant com.marios.swipephotocleaner android.permission.READ_MEDIA_VISUAL_USER_SELECTED
    adb shell am force-stop com.marios.swipephotocleaner
    adb shell am start -n com.marios.swipephotocleaner/.MainActivity
    python3 tools/capture-m06-screen.py LIMITED /tmp/swipe-m06-limited.png
    # The same emulator and test-only package now exercise full-access Home.
    adb shell pm grant com.marios.swipephotocleaner android.permission.READ_MEDIA_IMAGES
    adb shell am force-stop com.marios.swipephotocleaner
    adb shell am start -n com.marios.swipephotocleaner/.MainActivity
    python3 tools/capture-m06-screen.py FULL /tmp/swipe-m06-full.png
    adb shell dumpsys activity activities | grep -F "com.marios.swipephotocleaner" | sed -n '1,4p'
    # Synthetic-only screenshots are bounded and stay in the job logs.
    # No screenshots, debug APKs or personal images are uploaded as artifacts.
    python3 tools/log-m06-screenshots.py
    # Phase 2: inspect additional real empty-state Compose screens.
    # Fail on an inaccessible/missing screen; do not claim a screenshot without UI.
    python3 tools/capture-m07-basic.py
    python3 tools/log-m07-screenshots.py
    printf '%s\n' 'screenshots:PASS' >> "$RUNNER_TEMP/spc-emulator-stages.txt"
fi
