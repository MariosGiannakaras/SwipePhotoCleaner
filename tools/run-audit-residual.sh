#!/usr/bin/env bash
# Exact selected existing methods only; never ordinary connected or release gate.
set -euo pipefail
lane="${1:?audit lane}"
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REF:-}" = refs/heads/ci-audit-residual
case "$lane" in audit-accessibility|audit-timeout|audit-performance) ;; *) exit 2 ;; esac
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
adb shell getprop ro.build.fingerprint
app=com.marios.swipephotocleaner
runner="$app.test/androidx.test.runner.AndroidJUnitRunner"
out="$(mktemp -d "$RUNNER_TEMP/spc-residual.XXXXXXXX")"
key=data_sync_fgs_timeout_duration
changed=0
sync_changed=0
font_changed=0
nav_changed=0
old_nav=
nav_target=com.android.internal.systemui.navbar.threebutton
active_nav() {
    adb shell cmd overlay list --user 0 android | tr -d '\r' |
        awk '/^\[x\] com[.]android[.]internal[.]systemui[.]navbar[.]/ { print $2 }'
}
await_nav() {
    local expected="$1"
    for _ in $(seq 1 30); do
        if [[ "$(active_nav)" == "$expected" ]]; then return 0; fi
        sleep 1
    done
    echo "::error::Navigation overlay did not settle to $expected"
    return 1
}
old_font=
old_timeout=
old_sync=
effective_timeout() {
    adb shell dumpsys activity settings | tr -d '\r' | awk -v key="$key" '$1 ~ ("^" key "=") { sub("^[^=]*=", "", $1); print $1 }'
}
await_effective_timeout() {
    local expected="$1" observed=""
    for _ in $(seq 1 30); do
        observed="$(effective_timeout)" || return 1
        if [[ "$observed" == "$expected" ]]; then
            echo "AUDIT_FGS_EFFECTIVE_TIMEOUT=$observed"
            return 0
        fi
        sleep 1
    done
    echo "::error::ActivityManager effective timeout expected=$expected observed=$observed"
    return 1
}
old_effective=
cleanup() {
    local rc=$?
    if (( changed )); then
        local current_timeout
        current_timeout="$(adb shell device_config get activity_manager "$key" | tr -d '\r')" || rc=1
        if [[ "$current_timeout" != "$old_timeout" ]]; then
            if [[ "$old_timeout" == null ]]; then
                adb shell device_config delete activity_manager "$key" || rc=1
            else
                adb shell device_config put activity_manager "$key" "$old_timeout" || rc=1
            fi
        fi
        [[ "$(adb shell device_config get activity_manager "$key" | tr -d '\r')" == "$old_timeout" ]] || rc=1
        await_effective_timeout "$old_effective" || rc=1
    fi
    if (( sync_changed )); then
        adb shell cmd device_config set_sync_disabled_for_tests "$old_sync" || rc=1
        [[ "$(adb shell cmd device_config get_sync_disabled_for_tests | tr -d '\r')" == "$old_sync" ]] || rc=1
    fi
    if (( font_changed )); then
        if [[ "$old_font" == null ]]; then
            adb shell settings delete system font_scale || rc=1
        else
            adb shell settings put system font_scale "$old_font" || rc=1
        fi
        [[ "$(adb shell settings get system font_scale | tr -d '\r')" == "$old_font" ]] || rc=1
    fi
    if (( nav_changed )); then
        adb shell cmd overlay enable-exclusive --category --user 0 "$old_nav" || rc=1
        await_nav "$old_nav" || rc=1
    fi
    if (( rc != 0 )); then
        timeout 15s adb logcat -b crash -d -v threadtime -t 100 || true
        timeout 15s adb shell dumpsys activity exit-info "$app" | head -n 80 || true
    fi
    rm -rf "$out"
    exit "$rc"
}
trap cleanup EXIT
packages="$(adb shell pm list packages "$app" | tr -d '\r')"
if grep -Fxq -e "package:$app" -e "package:$app.test" -e "package:$app.m06fixture" <<< "$packages"; then
    echo "::error::Residual runner must have a fresh application baseline"
    exit 1
fi
python3 tools/check-emulator-display.py --fixture-apk m06fixture/build/outputs/apk/debug/m06fixture-debug.apk
adb install app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list instrumentation | tr -d '\r' | grep -Fx "instrumentation:$runner (target=$app)"
run_method() {
    local klass="$1" method="$2" flag="$3" rc=0
    adb logcat -c || return 1
    adb logcat -b crash -c || return 1
    local screen=""
    case "$flag" in
        spc_audit_checkbox) screen=audit-compare-failure ;;
        spc_audit_burst) screen=audit-burst-failure ;;
        spc_audit_compact_editor) screen=audit-editor-failure ;;
        spc_audit_landscape_editor) screen=audit-landscape-editor-ime ;;
        spc_editor_normal_save) screen=pair-editor-fields-diagnostic ;;
        spc_audit_compare_2x) screen=audit-compare-large-failure ;;
        spc_audit_compare_landscape) screen=audit-compare-landscape-failure ;;
    esac
    if [[ -n "$screen" ]]; then
        adb shell rm -f "/data/local/tmp/SwipePhotoCleanerM07/$screen.png" || return 1
    fi
    if [[ "$flag" == spc_audit_landscape_editor ]]; then
        adb shell rm -f /data/local/tmp/SwipePhotoCleanerM07/audit-landscape-editor-footer.png /data/local/tmp/SwipePhotoCleanerM07/audit-landscape-editor-failure.png || return 1
    fi
    local visual
    if [[ "$flag" == spc_audit_checkbox ]]; then
        for visual in comparison-group-actions audit-last-copy-labelled audit-folder-priority-labelled audit-keep-copy-labelled; do
            adb shell rm -f "/data/local/tmp/SwipePhotoCleanerM07/$visual.png" || return 1
        done
    fi
    local -a config_args=()
    if [[ "$lane" == audit-accessibility ]]; then
        config_args=(-e spc_audit_three_button true)
    fi
    timeout --signal=TERM --kill-after=20s 25m adb shell am instrument -w -r \
        -e class "$klass#$method" -e "$flag" true "${config_args[@]}" "$runner" |
        tr -d '\r' | tee "$out/$flag.txt" || rc=$?
    # Retain exact bounded synthetic observation lines even on a failed method.
    adb logcat -d -v brief -s SPC_AUDIT_A11Y:I SPC_A05_PERF:I SPC_AUDIT_TIMEOUT:I SPC_BATCH_NOTIFICATION:I SPC_M07_GESTURE:I ActivityManager:I '*:S' |
        tr -d '\r' > "$out/$flag.log" || return 1
    grep -E 'AUDIT_(NAV_MODE|REVIEW_SAFE|DENSE_ANALYSIS_OBSERVED|DENSE_ANALYSIS_PASS|REVIEW_2X_PASS|COMPARE_2X_PASS|COMPARE_2X_STAGE|COMPARE_SCROLL|COMPARE_LANDSCAPE_WINDOW|COMPARE_LANDSCAPE_ACTION|COMPARE_LANDSCAPE_FOCUS|COMPARE_LANDSCAPE_OBSERVED|COMPARE_LANDSCAPE_PASS|COMPARE_SHORT_HEADER_PASS|PHOTO_CONTRAST|PHOTO_CONTRAST_COMPLETE|LARGE_PHOTO_PASS|RESOURCE_CYCLES_PASS|ROOT_STATUS_CONTROL|ROOT_STATUS_OBSERVED|ROOT_STATUS_PASS|EDITOR_CONTRAST|COMPACT_EDITOR_GEOMETRY|COMPACT_EDITOR_PASS|ALIAS_OWNER_OBSERVED|ALIAS_OWNER_COMPLETE|LANDSCAPE_EDITOR_OBSERVED|LANDSCAPE_EDITOR_COMPLETE|LANDSCAPE_IME_NOTICE|LANDSCAPE_SCROLL|EDITOR_PATH|EDITOR_PATH_AFTER_TEXT|EDITOR_PATH_FAILURE|DENSE_DATE_PASS|PROVIDER_SCALE_PASS|PROVIDER_RESOURCE_PASS|PAIR_ACTIONS_PASS|REVIEW_ACTIONS_PASS|CHECKBOX_OBSERVED|CHECKBOX_VERIFIED|CHECKBOX_STAGE|STATUS_CONTROL|BATCH_STATUS_OBSERVED|FGS_PREWRITE_TIMEOUT_PASS|FGS_WAIT|FGS_FAILED_CLEANUP|BURST_BEFORE|BURST_FAILURE|BURST_SEPARATE_PASS|COMPARE_FAILURE|ISOLATED_GRANTS)|FGS .*timed out:.*MediaBatchService|real-release clock' "$out/$flag.log" | tail -n 80 || true
    # Retain exactly one bounded synthetic failure image from each failed
    # method. No screenshot is a substitute for the instrumentation oracle.
    if [[ -n "$screen" ]] && adb shell test -f "/data/local/tmp/SwipePhotoCleanerM07/$screen.png"; then
        timeout 15s adb pull "/data/local/tmp/SwipePhotoCleanerM07/$screen.png" "$out/$screen.png" >/dev/null &&
            python3 -c 'import sys; sys.path.insert(0,"tools"); from pathlib import Path; from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES; p=Path(sys.argv[1]); assert 100 < p.stat().st_size <= MAX_COMPACT_SOURCE_BYTES; emit_compact(sys.argv[2],p.read_bytes(),focused=True)' "$out/$screen.png" "${screen^^}" || echo "AUDIT_FAILURE_SCREEN_UNAVAILABLE $screen"
    fi
    if ! python3 tools/check-d24-instrumentation.py "$out/$flag.txt" "$klass" "$method"; then
        rc=1
    fi
    if [[ "$flag" == spc_audit_landscape_editor ]]; then
        for visual in audit-landscape-editor-footer audit-landscape-editor-failure; do
            if adb shell test -f "/data/local/tmp/SwipePhotoCleanerM07/$visual.png"; then
                timeout 15s adb pull "/data/local/tmp/SwipePhotoCleanerM07/$visual.png" "$out/$visual.png" >/dev/null &&
                    python3 -c 'import sys; sys.path.insert(0,"tools"); from pathlib import Path; from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES; p=Path(sys.argv[1]); assert 100 < p.stat().st_size <= MAX_COMPACT_SOURCE_BYTES; emit_compact(sys.argv[2],p.read_bytes(),focused=True)' "$out/$visual.png" "${visual^^}" || rc=1
            elif [[ "$visual" == audit-landscape-editor-footer && "$rc" == 0 ]]; then
                echo "AUDIT_VISUAL_NOT_CAPTURED $visual"
                rc=1
            fi
        done
    fi
    # Preserve the first failure before any guest reset or log clear.
    # All media and paths here belong to the synthetic disposable fixture.
    if (( rc != 0 )); then
        echo "AUDIT_METHOD_FAILURE_DIAGNOSTICS $flag"
        timeout 15s adb logcat -b crash -d -v threadtime -t 200 || true
        timeout 15s adb shell dumpsys activity exit-info "$app" | head -n 100 || true
        timeout 15s adb logcat -d -v threadtime -s AndroidRuntime:E libc:F DEBUG:F '*:S' | tail -n 120 || true
    fi
    if [[ "$flag" == spc_audit_checkbox ]]; then
        for visual in comparison-group-actions audit-last-copy-labelled audit-folder-priority-labelled audit-keep-copy-labelled; do
            if ! adb shell test -f "/data/local/tmp/SwipePhotoCleanerM07/$visual.png"; then
                echo "AUDIT_VISUAL_NOT_CAPTURED $visual"
                rc=1
                continue
            fi
            timeout 15s adb pull "/data/local/tmp/SwipePhotoCleanerM07/$visual.png" "$out/$visual.png" >/dev/null &&
                python3 -c 'import sys; sys.path.insert(0,"tools"); from pathlib import Path; from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES; p=Path(sys.argv[1]); assert 100 < p.stat().st_size <= MAX_COMPACT_SOURCE_BYTES; emit_compact(sys.argv[2],p.read_bytes(),focused=True)' "$out/$visual.png" "GUX04-${visual^^}" || rc=1
        done
    fi
    return "$rc"
}
if [[ "$lane" == audit-accessibility ]]; then
    failed=0
    # Deliberately use a different real platform navigation configuration.
    # Abort instead of silently running the already-verified gesture profile.
    old_nav="$(active_nav)"
    [[ "$old_nav" =~ ^com[.]android[.]internal[.]systemui[.]navbar[.][a-zA-Z0-9_]+$ ]]
    adb shell cmd overlay list --user 0 android | tr -d '\r' | grep -Fx -e "[ ] $nav_target" -e "[x] $nav_target"
    nav_changed=1
    adb shell cmd overlay enable-exclusive --category --user 0 "$nav_target"
    await_nav "$nav_target"
    echo "AUDIT_NAV_OVERLAY old=$old_nav active=$(active_nav)"
    # Inventory only: do not download or enable an unknown screen reader or
    # represent UIAutomation as a TalkBack session.
    echo "AUDIT_ACCESSIBILITY_SERVICES_BEGIN"
    adb shell cmd package query-services --brief --user 0 -a android.accessibilityservice.AccessibilityService || echo "AUDIT_SERVICE_INVENTORY_UNAVAILABLE"
    adb shell settings get secure enabled_accessibility_services || echo "AUDIT_ENABLED_SERVICES_UNAVAILABLE"
    echo "AUDIT_ACCESSIBILITY_SERVICES_END speech=NOT_RUN"
    old_font="$(adb shell settings get system font_scale | tr -d '\r')"
    [[ "$old_font" == null || "$old_font" =~ ^[0-9]+([.][0-9]+)?$ ]]
    font_changed=1
    adb shell settings put system font_scale 2.0
    [[ "$(adb shell settings get system font_scale | tr -d '\r')" == 2.0 ]]
    required=(audit-compare-landscape-initial audit-compare-landscape-results audit-compare-landscape-modal audit-compare-landscape-header audit-compare-landscape-exact-file audit-compare-landscape-exact-folder audit-compare-landscape-return)
    optional=(audit-compare-landscape-focus audit-compare-large-scroll)
    for visual in "${required[@]}" "${optional[@]}"; do
        adb shell rm -f "/data/local/tmp/SwipePhotoCleanerM07/$visual.png"
    done
    # The same strict Compare journey now checks the new three-button profile.
    run_method "$app.data.SimilarityDeviceTest" bundledModelExecutesLocallyAndExactVisualScannerNeverWritesMedia spc_audit_compare_landscape || failed=1
    [[ "$(grep -c 'AUDIT_COMPARE_LANDSCAPE_PASS rotation=true modal=true retained=true originals_unchanged=true queue_unchanged=true' "$out/spc_audit_compare_landscape.log" || true)" == 1 ]] || failed=1
    [[ "$(grep -c 'AUDIT_COMPARE_SHORT_HEADER_PASS scope=true categories=true exact_file=true exact_folder=true burst=true retained=true' "$out/spc_audit_compare_landscape.log" || true)" == 1 ]] || failed=1
    for visual in "${required[@]}" "${optional[@]}"; do
        if adb shell test -f "/data/local/tmp/SwipePhotoCleanerM07/$visual.png"; then
            timeout 15s adb pull "/data/local/tmp/SwipePhotoCleanerM07/$visual.png" "$out/$visual.png" >/dev/null &&
                python3 -c 'import sys; sys.path.insert(0,"tools"); from pathlib import Path; from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES; p=Path(sys.argv[1]); assert 100 < p.stat().st_size <= MAX_COMPACT_SOURCE_BYTES; emit_compact(sys.argv[2],p.read_bytes(),focused=True)' "$out/$visual.png" "${visual^^}" || failed=1
        elif [[ " ${required[*]} " == *" $visual "* ]]; then
            echo "AUDIT_VISUAL_NOT_CAPTURED $visual"
            failed=1
        fi
    done
    # The previous gesture portrait Compare/Review/editor results are retained.
    # Cover two additional critical modal/IME owners in the new nav profile.
    for visual in audit-review-large-selected audit-review-large-consent; do
        adb shell rm -f "/data/local/tmp/SwipePhotoCleanerM07/$visual.png"
    done
    run_method "$app.data.MediaStoreDeviceTest" actualReviewPreviewSelectionAndCancelledBatchKeepsOriginalImage spc_audit_review_2x || failed=1
    [[ "$(grep -c 'AUDIT_REVIEW_2X_PASS font=2.0 selected=1 select_all=true consent_controls=true cancel=true original_unchanged=true queue_unchanged=true' "$out/spc_audit_review_2x.log" || true)" == 1 ]] || failed=1
    for tag in reviewSelectionToggle reviewSelectAll reviewExecute:move reviewConfirmContinue reviewConfirmCancel; do
        [[ "$(grep -c "AUDIT_REVIEW_SAFE tag=$tag .*nav_mode=0" "$out/spc_audit_review_2x.log" || true)" == 1 ]] || failed=1
    done
    for visual in audit-review-large-selected audit-review-large-consent; do
        if adb shell test -f "/data/local/tmp/SwipePhotoCleanerM07/$visual.png"; then
            timeout 15s adb pull "/data/local/tmp/SwipePhotoCleanerM07/$visual.png" "$out/$visual.png" >/dev/null &&
                python3 -c 'import sys; sys.path.insert(0,"tools"); from pathlib import Path; from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES; p=Path(sys.argv[1]); assert 100 < p.stat().st_size <= MAX_COMPACT_SOURCE_BYTES; emit_compact(sys.argv[2],p.read_bytes(),focused=True)' "$out/$visual.png" "${visual^^}" || failed=1
        else
            echo "AUDIT_VISUAL_NOT_CAPTURED $visual"
            failed=1
        fi
    done
    run_method "$app.data.MediaStoreDeviceTest" pairEditorUiPreservesQueuedOldDestinationAcrossRestart spc_audit_landscape_editor || failed=1
    [[ "$(grep -c 'AUDIT_NAV_MODE editor=0 font=2.0 landscape=true' "$out/spc_audit_landscape_editor.log" || true)" == 1 ]] || failed=1
    [[ "$(grep -c 'AUDIT_LANDSCAPE_EDITOR_COMPLETE .*recovered=true footer_reachable=true other_field_reachable=true no_save=true queue_unchanged=true' "$out/spc_audit_landscape_editor.log" || true)" == 1 ]] || failed=1
    [[ "$(grep -c 'AUDIT_COMPARE_LANDSCAPE_WINDOW .*nav_mode=0' "$out/spc_audit_compare_landscape.log" || true)" -gt 0 ]] || failed=1
    test "$failed" = 0
    echo "AUDIT_RESIDUAL_THREE_BUTTON_COMPLETE methods=3 font=2.0"
elif [[ "$lane" == audit-performance ]]; then
    run_method "$app.data.MediaPerformanceDeviceTest" boundedProviderScanThumbnailAndVerifiedMoveCosts spc_audit_dense_analysis
    [[ "$(grep -c 'AUDIT_DENSE_ANALYSIS_OBSERVED rows=96 ' "$out/spc_audit_dense_analysis.log" || true)" == 1 ]]
    [[ "$(grep -c 'AUDIT_DENSE_ANALYSIS_PASS rows=96 all_stages=true unchanged=96 queue_unchanged=true' "$out/spc_audit_dense_analysis.log" || true)" == 1 ]]
    echo "AUDIT_RESIDUAL_DENSE_ANALYSIS_COMPLETE methods=1"
else
    # Match the CTS timeout setup: disable remote sync only on this disposable
    # guest and confirm the live ActivityManager value, not just stored config.
    old_sync="$(adb shell cmd device_config get_sync_disabled_for_tests | tr -d '\r')"
    case "$old_sync" in none|until_reboot|persistent) ;; *) echo "::error::Unknown device_config sync mode: $old_sync"; exit 1 ;; esac
    old_timeout="$(adb shell device_config get activity_manager "$key" | tr -d '\r')"
    [[ "$old_timeout" == null || "$old_timeout" =~ ^[0-9]+$ ]]
    old_effective="$(effective_timeout)"
    [[ "$old_effective" =~ ^[0-9]+$ ]]
    sync_changed=1
    adb shell cmd device_config set_sync_disabled_for_tests until_reboot
    test "$(adb shell cmd device_config get_sync_disabled_for_tests | tr -d '\r')" = until_reboot
    changed=1
    adb shell device_config put activity_manager "$key" 15000
    test "$(adb shell device_config get activity_manager "$key" | tr -d '\r')" = 15000
    await_effective_timeout 15000
    run_method "$app.data.MediaStoreDeviceTest" approvedForeignBatchContinuesAfterActivityClosesAndReportsNotification spc_audit_fgs_timeout
    [[ "$(grep -c 'AUDIT_FGS_PREWRITE_TIMEOUT_PASS ' "$out/spc_audit_fgs_timeout.log" || true)" == 1 ]]
    # Android itself, not just an application result, must identify the
    # real timed-out foreground service. No test invokes its callback.
    [[ "$(grep -Ec 'FGS [(]dataSync[)] timed out:.*com[.]marios[.]swipephotocleaner.*MediaBatchService' "$out/spc_audit_fgs_timeout.log" || true)" == 1 ]]
    if grep -Eq 'FGS Crashed:.*MediaBatchService|did not stop within its timeout:.*MediaBatchService' "$out/spc_audit_fgs_timeout.log"; then exit 1; fi
    echo "AUDIT_RESIDUAL_TIMEOUT_COMPLETE phase=prewrite os_timeout=true"
fi
