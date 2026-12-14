#!/usr/bin/env bash
# Synthetic JPEGs only. Owned and separate-UID lanes use independent hosted emulators.
set -euo pipefail
host_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
adb shell getprop ro.build.fingerprint
app=com.marios.swipephotocleaner
scope="${SPC_D24_SCOPE:-owned}"
[[ "$scope" == owned || "$scope" == foreign || "$scope" == burst-batch || "$scope" == date-batch || "$scope" == reindex || "$scope" == reindex-journal || "$scope" == reindex-recovery || "$scope" == reindex-recovery-restart || "$scope" == reindex-kill ]]
klass="$app.data.MediaPerformanceDeviceTest"
method=boundedProviderScanThumbnailAndVerifiedMoveCosts
installed="$(adb shell pm list packages "$app" | tr -d '\r')"
test -z "$installed"
adb install app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
if [[ "$scope" != owned ]]; then
  adb install m06fixture/build/outputs/apk/debug/m06fixture-debug.apk
fi
adb shell pm grant "$app" android.permission.READ_MEDIA_IMAGES
adb shell pm grant "$app" android.permission.ACCESS_MEDIA_LOCATION
if [[ "$scope" == date-batch || "$scope" == burst-batch ]]; then
  # The opt-in UI probe tests write consent, not notification permission.
  adb shell pm grant "$app" android.permission.POST_NOTIFICATIONS
fi
report="$(mktemp)"
trace="$(mktemp)"
cleanup() {
  rm -f "$report" "$trace"
}
trap cleanup EXIT
run_probe() (
  set -euo pipefail
  mode="$1"
  marker="$2"
  outcome=""
  tag=SPC_D24_PROBE
  argument="$mode"
  if [[ "$scope" != owned ]]; then tag=SPC_D24_FOREIGN; argument="foreign-$mode"; fi
  adb logcat -c
  trap 'echo "D24_REPAIR_PROBE_TRACE_BEGIN mode=$mode"; adb logcat -d -v brief -s "$tag:I" AndroidRuntime:E || true; echo "D24_REPAIR_PROBE_TRACE_END mode=$mode"' EXIT
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly "$argument" \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" | tr -d '\r' | tee "$report"
  python3 "$host_dir/check-d24-instrumentation.py" "$report" "$klass" "$method"
  adb logcat -d -v brief -s "$tag:I" > "$trace"
  if [[ "$scope" == owned ]]; then
    python3 "$host_dir/check-d24-owned-trace.py" "$mode" "$trace"
  elif [[ "$scope" == reindex-recovery || "$scope" == reindex-recovery-restart ]]; then
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    if [[ "$mode" == reindex-recovery-start ]]; then
      expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_RECOVERY_STOP stage=REINDEX_RETURNED writes=1 terminal_refused=true
FOREIGN_RECOVERY_START durable_return=true fixtures_retained=true
MARKERS
)"
    elif [[ "$mode" == reindex-recovery-resume && "$scope" == reindex-recovery ]] ||
         [[ "$mode" == reindex-recovery-restart && "$scope" == reindex-recovery-restart ]]; then
      if [[ "$mode" == reindex-recovery-resume ]]; then
        witness="${observed%% device_changed=true other_evidence_exact=true grant_absent=true journal_retained=true replay_refused=true recovery_verified=false' ]]; then
        expected="$observed"
        outcome='D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=false'
      else
        rebooted=false
        if [[ "$mode" == reindex-recovery-resume ]]; then rebooted=true; fi
        grant=absent
        if [[ "$rebooted" == false && "$observed" == "FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=present peer_grant=absent"$'\n'* ]]; then
          grant=present
        fi
        expected="$(cat <<MARKERS
FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=$grant peer_grant=absent
FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true
FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true
FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=$rebooted external_samsung=NOT_RUN
MARKERS
)"
        test "$observed" = "$expected"
        outcome="D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=true selected_grant=$grant reboot=$rebooted"
      fi
    else
      exit 1
    fi
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex-kill ]]; then
    test "$mode" = reindex-kill-resume
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    first="$(printf '%s\n' "$observed" | head -n 1)"
    [[ "$first" =~ ^FOREIGN_KILL_FENCED\ old_pid=([1-9][0-9]*)\ new_pid=([1-9][0-9]*)\ stage=REINDEX_INTENT\ exact=true\ grants_absent=true\ journal_retained=true\ replay_refused=true$ ]]
    test "${BASH_REMATCH[1]}" = "$kill_pid"
    test "${BASH_REMATCH[2]}" != "$kill_pid"
    expected="$first"$'\n''FOREIGN_KILL_PROBE safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == burst-batch ]]; then
    test "$mode" = burst-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_BURST_BATCH_PREFLIGHT scenario=subset selected=1 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=subset selected=1 verified=1 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=subset durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=subset count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=all selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_BURST_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=all count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=stop selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=stop count=3
FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true
FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == date-batch ]]; then
    test "$mode" = date-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_REPAIR_ACTIVITY_LIFECYCLE stopped_wait=true destruction_cancel=true late_result_isolated=true recreation_isolated=true
FOREIGN_DATE_BATCH_PREFLIGHT scenario=all selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=all count=4
FOREIGN_DATE_BATCH_PREFLIGHT scenario=stop selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=stop count=4
FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true
FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
  elif [[ "$scope" == reindex-journal ]]; then
    test "$mode" = reindex-journal
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_JOURNALED_REINDEX_RESULT result=VERIFIED exact=true unresolved=false
FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex ]]; then
    test "$mode" = reindex
    # Compare complete ordered trace, including contradictory/extra markers.
    # logcat -v brief emits one I/TAG( PID): message per Log.i invocation.
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_REINDEX_DENIAL unchanged=true selected_grant=false peer_grant=false
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_REINDEX_INTENT published_before=true selected_only=true
FOREIGN_REINDEX_RETURN count=1
FOREIGN_REINDEX_READBACK stage=immediate exact=true
FOREIGN_REINDEX_READBACK stage=settled exact=true
FOREIGN_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  else
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=false result=0$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=true result=-1$' "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_EXECUTOR mode=$mode result=VERIFIED$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_PROBE mode=$mode verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true external_samsung=NOT_RUN$" "$trace")" = 1
    if [[ "$mode" == date ]]; then
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=1 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=2 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace")" = 2
    else
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace" || true)" = 0
    fi
  fi
  if [[ -n "$outcome" ]]; then echo "$outcome"; fi
  echo "D24_DIAGNOSTIC_EXECUTED mode=$mode; capability conclusions require actual readback"
)
# Recovery uses independent fresh fixtures on two hosted emulators.
# Distinguish application restart from a full reboot/remount.
if [[ "$scope" == reindex-recovery || "$scope" == reindex-recovery-restart ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  # Explicit subshells keep errexit active even while capturing status.
  set +e
  run_probe reindex-recovery-start FOREIGN_RECOVERY_START
  start_status=$?
  set -e
  test "$start_status" = 0
  if [[ "$scope" == reindex-recovery-restart ]]; then
    adb shell am force-stop "$app"
    set +e
    remaining="$(adb shell pidof "$app" | tr -d '\r')"
    # pipefail retains the pidof exit status; require the explicit not-found code.
    pid_status=$?
    set -e
    test "$pid_status" = 1
    test -z "$remaining"
    test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
    test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
    echo 'D24_RECOVERY_RESTART same_boot=true app_stopped=true'
    resume_mode=reindex-recovery-restart
  else
    adb reboot
    boot_after="$(timeout --signal=TERM --kill-after=10s 240s bash -c '
    set -euo pipefail
    adb wait-for-device
    while :; do
      id="$(adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d "\r" || true)"
      ready="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d "\r" || true)"
      if [[ "$id" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$id" != "$1" && "$ready" == 1 ]]; then
        printf "%s\n" "$id"
        break
      fi
      sleep 2
    done
  ' _ "$boot_before")"
    [[ "$boot_after" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$boot_after" != "$boot_before" ]]
    test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
    echo 'D24_RECOVERY_REBOOT distinct_boot=true boot_completed=true'
    resume_mode=reindex-recovery-resume
  fi
  set +e
  run_probe "$resume_mode" FOREIGN_RECOVERY_PROBE
  resume_status=$?
  set -e
  echo "D24_RECOVERY_DIAGNOSTIC_RESULTS scope=$scope start_exit=$start_status resume_exit=$resume_status external_samsung=NOT_RUN"
  test "$resume_status" = 0
  exit
fi
# Interrupt a live process after actual provider return but before durable
# RETURNED. Synthetic fixture only; normal start success is forbidden.
if [[ "$scope" == reindex-kill ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  adb logcat -c
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly foreign-reindex-kill-start \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" >"$report" 2>&1 &
  instrument_pid=$!
  trap 'kill "$instrument_pid" 2>/dev/null || true; cleanup' EXIT
  kill_pid=""
  deadline=$((SECONDS + 420))
  while (( SECONDS < deadline )); do
    kill -0 "$instrument_pid" 2>/dev/null || break
    adb logcat -d -v brief -s SPC_D24_FOREIGN:I >"$trace"
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    ready="$(printf '%s\n' "$observed" | tail -n 1)"
    if [[ "$ready" =~ ^FOREIGN_KILL_READY\ stage=REINDEX_INTENT\ writes=1\ exact=true\ pid=([1-9][0-9]*)$ ]]; then
      kill_pid="${BASH_REMATCH[1]}"
      break
    fi
    sleep 1
  done
  test -n "$kill_pid"
  expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
MARKERS
)"
  test "$observed" = "$expected"$'\n'"$ready"
  test "$(adb shell pidof "$app" | tr -d '\r')" = "$kill_pid"
  kill -0 "$instrument_pid"
  adb shell am force-stop "$app"
  set +e
  wait "$instrument_pid"
  instrument_status=$?
  remaining="$(adb shell pidof "$app" | tr -d '\r')"
  pid_status=$?
  set -e
  trap cleanup EXIT
  cat "$report"
  test "$instrument_status" != 124
  test "$instrument_status" != 137
  test "$pid_status" = 1
  test -z "$remaining"
  test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
  tr -d '\r' <"$report" >"$trace"
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: class=$klass" "$trace")" = 1
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: test=$method" "$trace")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$trace")" = 1
  test "$(grep -Fxc 'OK (1 test)' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_CODE: -1' "$trace" || true)" = 0
  echo "D24_KILL_START live_pid=$kill_pid app_stopped=true same_boot=true actual_write_returned=true"
  run_probe reindex-kill-resume FOREIGN_KILL_PROBE
  echo 'D24_KILL_DIAGNOSTIC_RESULTS safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
  exit
fi
# One batch invocation covers independent subset/all/partial-stop fixtures.
if [[ "$scope" == burst-batch ]]; then
  set +e
  run_probe burst-batch FOREIGN_BURST_BATCH_PROBE
  batch_status=$?
  set -e
  echo "D24_BURST_BATCH_DIAGNOSTIC_RESULTS scope=$scope batch_exit=$batch_status external_samsung=NOT_RUN"
  test "$batch_status" = 0
  exit
fi
# Date batch shares the exact method gate, with a complete ordered trace.
if [[ "$scope" == date-batch ]]; then
  run_probe date-batch FOREIGN_DATE_BATCH_PROBE
  echo 'D24_DATE_BATCH_DIAGNOSTIC_RESULTS all=true partial_stop=true external_samsung=NOT_RUN'
  exit
fi
# Isolate the provider-only hypothesis on its own fresh emulator.
if [[ "$scope" == reindex || "$scope" == reindex-journal ]]; then
  set +e
  run_probe "$scope" FOREIGN_REINDEX_PROBE
  reindex_status=$?
  set -e
  echo "D24_REINDEX_DIAGNOSTIC_RESULTS scope=$scope reindex_exit=$reindex_status external_samsung=NOT_RUN"
  test "$reindex_status" = 0
  exit
fi
# Run both independent fixtures even if one fails. Burst first so a
# potentially outstanding date scanner cannot overlap a later mutation.
set +e
run_probe burst BURST_PROVIDER_PROBE
burst_status=$?
run_probe date DATE_PROVIDER_PROBE
date_status=$?
set -e
echo "D24_DIAGNOSTIC_RESULTS scope=$scope burst_exit=$burst_status date_exit=$date_status external_samsung=NOT_RUN"
test "$burst_status" = 0
test "$date_status" = 0
\n'*}"
        witness_pattern='^FOREIGN_RECOVERY_REMOUNT_WITNESS selected_ctime=(same|changed) selected_mtime=(same|changed) selected_path_uuid=(same|changed|unavailable|default) selected_volume_uuid=(same|changed|unavailable) selected_volume=(same|changed|unavailable) peer_ctime=(same|changed) peer_mtime=(same|changed) peer_path_uuid=(same|changed|unavailable|default) peer_volume_uuid=(same|changed|unavailable) peer_volume=(same|changed|unavailable) read_only=true device_changed=true other_evidence_exact=true grant_absent=true journal_retained=true replay_refused=true recovery_verified=false' ]]; then
        expected="$observed"
        outcome='D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=false'
      else
        rebooted=false
        if [[ "$mode" == reindex-recovery-resume ]]; then rebooted=true; fi
        grant=absent
        if [[ "$rebooted" == false && "$observed" == "FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=present peer_grant=absent"$'\n'* ]]; then
          grant=present
        fi
        expected="$(cat <<MARKERS
FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=$grant peer_grant=absent
FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true
FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true
FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=$rebooted external_samsung=NOT_RUN
MARKERS
)"
        test "$observed" = "$expected"
        outcome="D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=true selected_grant=$grant reboot=$rebooted"
      fi
    else
      exit 1
    fi
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex-kill ]]; then
    test "$mode" = reindex-kill-resume
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    first="$(printf '%s\n' "$observed" | head -n 1)"
    [[ "$first" =~ ^FOREIGN_KILL_FENCED\ old_pid=([1-9][0-9]*)\ new_pid=([1-9][0-9]*)\ stage=REINDEX_INTENT\ exact=true\ grants_absent=true\ journal_retained=true\ replay_refused=true$ ]]
    test "${BASH_REMATCH[1]}" = "$kill_pid"
    test "${BASH_REMATCH[2]}" != "$kill_pid"
    expected="$first"$'\n''FOREIGN_KILL_PROBE safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == burst-batch ]]; then
    test "$mode" = burst-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_BURST_BATCH_PREFLIGHT scenario=subset selected=1 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=subset selected=1 verified=1 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=subset durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=subset count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=all selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_BURST_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=all count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=stop selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=stop count=3
FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true
FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == date-batch ]]; then
    test "$mode" = date-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_REPAIR_ACTIVITY_LIFECYCLE stopped_wait=true destruction_cancel=true late_result_isolated=true recreation_isolated=true
FOREIGN_DATE_BATCH_PREFLIGHT scenario=all selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=all count=4
FOREIGN_DATE_BATCH_PREFLIGHT scenario=stop selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=stop count=4
FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true
FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
  elif [[ "$scope" == reindex-journal ]]; then
    test "$mode" = reindex-journal
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_JOURNALED_REINDEX_RESULT result=VERIFIED exact=true unresolved=false
FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex ]]; then
    test "$mode" = reindex
    # Compare complete ordered trace, including contradictory/extra markers.
    # logcat -v brief emits one I/TAG( PID): message per Log.i invocation.
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_REINDEX_DENIAL unchanged=true selected_grant=false peer_grant=false
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_REINDEX_INTENT published_before=true selected_only=true
FOREIGN_REINDEX_RETURN count=1
FOREIGN_REINDEX_READBACK stage=immediate exact=true
FOREIGN_REINDEX_READBACK stage=settled exact=true
FOREIGN_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  else
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=false result=0$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=true result=-1$' "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_EXECUTOR mode=$mode result=VERIFIED$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_PROBE mode=$mode verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true external_samsung=NOT_RUN$" "$trace")" = 1
    if [[ "$mode" == date ]]; then
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=1 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=2 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace")" = 2
    else
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace" || true)" = 0
    fi
  fi
  if [[ -n "$outcome" ]]; then echo "$outcome"; fi
  echo "D24_DIAGNOSTIC_EXECUTED mode=$mode; capability conclusions require actual readback"
)
# Recovery uses independent fresh fixtures on two hosted emulators.
# Distinguish application restart from a full reboot/remount.
if [[ "$scope" == reindex-recovery || "$scope" == reindex-recovery-restart ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  # Explicit subshells keep errexit active even while capturing status.
  set +e
  run_probe reindex-recovery-start FOREIGN_RECOVERY_START
  start_status=$?
  set -e
  test "$start_status" = 0
  if [[ "$scope" == reindex-recovery-restart ]]; then
    adb shell am force-stop "$app"
    set +e
    remaining="$(adb shell pidof "$app" | tr -d '\r')"
    # pipefail retains the pidof exit status; require the explicit not-found code.
    pid_status=$?
    set -e
    test "$pid_status" = 1
    test -z "$remaining"
    test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
    test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
    echo 'D24_RECOVERY_RESTART same_boot=true app_stopped=true'
    resume_mode=reindex-recovery-restart
  else
    adb reboot
    boot_after="$(timeout --signal=TERM --kill-after=10s 240s bash -c '
    set -euo pipefail
    adb wait-for-device
    while :; do
      id="$(adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d "\r" || true)"
      ready="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d "\r" || true)"
      if [[ "$id" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$id" != "$1" && "$ready" == 1 ]]; then
        printf "%s\n" "$id"
        break
      fi
      sleep 2
    done
  ' _ "$boot_before")"
    [[ "$boot_after" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$boot_after" != "$boot_before" ]]
    test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
    echo 'D24_RECOVERY_REBOOT distinct_boot=true boot_completed=true'
    resume_mode=reindex-recovery-resume
  fi
  set +e
  run_probe "$resume_mode" FOREIGN_RECOVERY_PROBE
  resume_status=$?
  set -e
  echo "D24_RECOVERY_DIAGNOSTIC_RESULTS scope=$scope start_exit=$start_status resume_exit=$resume_status external_samsung=NOT_RUN"
  test "$resume_status" = 0
  exit
fi
# Interrupt a live process after actual provider return but before durable
# RETURNED. Synthetic fixture only; normal start success is forbidden.
if [[ "$scope" == reindex-kill ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  adb logcat -c
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly foreign-reindex-kill-start \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" >"$report" 2>&1 &
  instrument_pid=$!
  trap 'kill "$instrument_pid" 2>/dev/null || true; cleanup' EXIT
  kill_pid=""
  deadline=$((SECONDS + 420))
  while (( SECONDS < deadline )); do
    kill -0 "$instrument_pid" 2>/dev/null || break
    adb logcat -d -v brief -s SPC_D24_FOREIGN:I >"$trace"
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    ready="$(printf '%s\n' "$observed" | tail -n 1)"
    if [[ "$ready" =~ ^FOREIGN_KILL_READY\ stage=REINDEX_INTENT\ writes=1\ exact=true\ pid=([1-9][0-9]*)$ ]]; then
      kill_pid="${BASH_REMATCH[1]}"
      break
    fi
    sleep 1
  done
  test -n "$kill_pid"
  expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
MARKERS
)"
  test "$observed" = "$expected"$'\n'"$ready"
  test "$(adb shell pidof "$app" | tr -d '\r')" = "$kill_pid"
  kill -0 "$instrument_pid"
  adb shell am force-stop "$app"
  set +e
  wait "$instrument_pid"
  instrument_status=$?
  remaining="$(adb shell pidof "$app" | tr -d '\r')"
  pid_status=$?
  set -e
  trap cleanup EXIT
  cat "$report"
  test "$instrument_status" != 124
  test "$instrument_status" != 137
  test "$pid_status" = 1
  test -z "$remaining"
  test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
  tr -d '\r' <"$report" >"$trace"
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: class=$klass" "$trace")" = 1
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: test=$method" "$trace")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$trace")" = 1
  test "$(grep -Fxc 'OK (1 test)' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_CODE: -1' "$trace" || true)" = 0
  echo "D24_KILL_START live_pid=$kill_pid app_stopped=true same_boot=true actual_write_returned=true"
  run_probe reindex-kill-resume FOREIGN_KILL_PROBE
  echo 'D24_KILL_DIAGNOSTIC_RESULTS safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
  exit
fi
# One batch invocation covers independent subset/all/partial-stop fixtures.
if [[ "$scope" == burst-batch ]]; then
  set +e
  run_probe burst-batch FOREIGN_BURST_BATCH_PROBE
  batch_status=$?
  set -e
  echo "D24_BURST_BATCH_DIAGNOSTIC_RESULTS scope=$scope batch_exit=$batch_status external_samsung=NOT_RUN"
  test "$batch_status" = 0
  exit
fi
# Date batch shares the exact method gate, with a complete ordered trace.
if [[ "$scope" == date-batch ]]; then
  run_probe date-batch FOREIGN_DATE_BATCH_PROBE
  echo 'D24_DATE_BATCH_DIAGNOSTIC_RESULTS all=true partial_stop=true external_samsung=NOT_RUN'
  exit
fi
# Isolate the provider-only hypothesis on its own fresh emulator.
if [[ "$scope" == reindex || "$scope" == reindex-journal ]]; then
  set +e
  run_probe "$scope" FOREIGN_REINDEX_PROBE
  reindex_status=$?
  set -e
  echo "D24_REINDEX_DIAGNOSTIC_RESULTS scope=$scope reindex_exit=$reindex_status external_samsung=NOT_RUN"
  test "$reindex_status" = 0
  exit
fi
# Run both independent fixtures even if one fails. Burst first so a
# potentially outstanding date scanner cannot overlap a later mutation.
set +e
run_probe burst BURST_PROVIDER_PROBE
burst_status=$?
run_probe date DATE_PROVIDER_PROBE
date_status=$?
set -e
echo "D24_DIAGNOSTIC_RESULTS scope=$scope burst_exit=$burst_status date_exit=$date_status external_samsung=NOT_RUN"
test "$burst_status" = 0
test "$date_status" = 0

        [[ "$witness" =~ $witness_pattern ]]
        [[ "$observed" == * device_changed=true other_evidence_exact=true grant_absent=true journal_retained=true replay_refused=true recovery_verified=false' ]]; then
        expected="$observed"
        outcome='D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=false'
      else
        rebooted=false
        if [[ "$mode" == reindex-recovery-resume ]]; then rebooted=true; fi
        grant=absent
        if [[ "$rebooted" == false && "$observed" == "FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=present peer_grant=absent"$'\n'* ]]; then
          grant=present
        fi
        expected="$(cat <<MARKERS
FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=$grant peer_grant=absent
FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true
FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true
FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=$rebooted external_samsung=NOT_RUN
MARKERS
)"
        test "$observed" = "$expected"
        outcome="D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=true selected_grant=$grant reboot=$rebooted"
      fi
    else
      exit 1
    fi
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex-kill ]]; then
    test "$mode" = reindex-kill-resume
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    first="$(printf '%s\n' "$observed" | head -n 1)"
    [[ "$first" =~ ^FOREIGN_KILL_FENCED\ old_pid=([1-9][0-9]*)\ new_pid=([1-9][0-9]*)\ stage=REINDEX_INTENT\ exact=true\ grants_absent=true\ journal_retained=true\ replay_refused=true$ ]]
    test "${BASH_REMATCH[1]}" = "$kill_pid"
    test "${BASH_REMATCH[2]}" != "$kill_pid"
    expected="$first"$'\n''FOREIGN_KILL_PROBE safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == burst-batch ]]; then
    test "$mode" = burst-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_BURST_BATCH_PREFLIGHT scenario=subset selected=1 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=subset selected=1 verified=1 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=subset durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=subset count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=all selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_BURST_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=all count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=stop selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=stop count=3
FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true
FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == date-batch ]]; then
    test "$mode" = date-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_REPAIR_ACTIVITY_LIFECYCLE stopped_wait=true destruction_cancel=true late_result_isolated=true recreation_isolated=true
FOREIGN_DATE_BATCH_PREFLIGHT scenario=all selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=all count=4
FOREIGN_DATE_BATCH_PREFLIGHT scenario=stop selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=stop count=4
FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true
FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
  elif [[ "$scope" == reindex-journal ]]; then
    test "$mode" = reindex-journal
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_JOURNALED_REINDEX_RESULT result=VERIFIED exact=true unresolved=false
FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex ]]; then
    test "$mode" = reindex
    # Compare complete ordered trace, including contradictory/extra markers.
    # logcat -v brief emits one I/TAG( PID): message per Log.i invocation.
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_REINDEX_DENIAL unchanged=true selected_grant=false peer_grant=false
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_REINDEX_INTENT published_before=true selected_only=true
FOREIGN_REINDEX_RETURN count=1
FOREIGN_REINDEX_READBACK stage=immediate exact=true
FOREIGN_REINDEX_READBACK stage=settled exact=true
FOREIGN_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  else
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=false result=0$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=true result=-1$' "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_EXECUTOR mode=$mode result=VERIFIED$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_PROBE mode=$mode verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true external_samsung=NOT_RUN$" "$trace")" = 1
    if [[ "$mode" == date ]]; then
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=1 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=2 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace")" = 2
    else
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace" || true)" = 0
    fi
  fi
  if [[ -n "$outcome" ]]; then echo "$outcome"; fi
  echo "D24_DIAGNOSTIC_EXECUTED mode=$mode; capability conclusions require actual readback"
)
# Recovery uses independent fresh fixtures on two hosted emulators.
# Distinguish application restart from a full reboot/remount.
if [[ "$scope" == reindex-recovery || "$scope" == reindex-recovery-restart ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  # Explicit subshells keep errexit active even while capturing status.
  set +e
  run_probe reindex-recovery-start FOREIGN_RECOVERY_START
  start_status=$?
  set -e
  test "$start_status" = 0
  if [[ "$scope" == reindex-recovery-restart ]]; then
    adb shell am force-stop "$app"
    set +e
    remaining="$(adb shell pidof "$app" | tr -d '\r')"
    # pipefail retains the pidof exit status; require the explicit not-found code.
    pid_status=$?
    set -e
    test "$pid_status" = 1
    test -z "$remaining"
    test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
    test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
    echo 'D24_RECOVERY_RESTART same_boot=true app_stopped=true'
    resume_mode=reindex-recovery-restart
  else
    adb reboot
    boot_after="$(timeout --signal=TERM --kill-after=10s 240s bash -c '
    set -euo pipefail
    adb wait-for-device
    while :; do
      id="$(adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d "\r" || true)"
      ready="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d "\r" || true)"
      if [[ "$id" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$id" != "$1" && "$ready" == 1 ]]; then
        printf "%s\n" "$id"
        break
      fi
      sleep 2
    done
  ' _ "$boot_before")"
    [[ "$boot_after" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$boot_after" != "$boot_before" ]]
    test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
    echo 'D24_RECOVERY_REBOOT distinct_boot=true boot_completed=true'
    resume_mode=reindex-recovery-resume
  fi
  set +e
  run_probe "$resume_mode" FOREIGN_RECOVERY_PROBE
  resume_status=$?
  set -e
  echo "D24_RECOVERY_DIAGNOSTIC_RESULTS scope=$scope start_exit=$start_status resume_exit=$resume_status external_samsung=NOT_RUN"
  test "$resume_status" = 0
  exit
fi
# Interrupt a live process after actual provider return but before durable
# RETURNED. Synthetic fixture only; normal start success is forbidden.
if [[ "$scope" == reindex-kill ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  adb logcat -c
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly foreign-reindex-kill-start \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" >"$report" 2>&1 &
  instrument_pid=$!
  trap 'kill "$instrument_pid" 2>/dev/null || true; cleanup' EXIT
  kill_pid=""
  deadline=$((SECONDS + 420))
  while (( SECONDS < deadline )); do
    kill -0 "$instrument_pid" 2>/dev/null || break
    adb logcat -d -v brief -s SPC_D24_FOREIGN:I >"$trace"
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    ready="$(printf '%s\n' "$observed" | tail -n 1)"
    if [[ "$ready" =~ ^FOREIGN_KILL_READY\ stage=REINDEX_INTENT\ writes=1\ exact=true\ pid=([1-9][0-9]*)$ ]]; then
      kill_pid="${BASH_REMATCH[1]}"
      break
    fi
    sleep 1
  done
  test -n "$kill_pid"
  expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
MARKERS
)"
  test "$observed" = "$expected"$'\n'"$ready"
  test "$(adb shell pidof "$app" | tr -d '\r')" = "$kill_pid"
  kill -0 "$instrument_pid"
  adb shell am force-stop "$app"
  set +e
  wait "$instrument_pid"
  instrument_status=$?
  remaining="$(adb shell pidof "$app" | tr -d '\r')"
  pid_status=$?
  set -e
  trap cleanup EXIT
  cat "$report"
  test "$instrument_status" != 124
  test "$instrument_status" != 137
  test "$pid_status" = 1
  test -z "$remaining"
  test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
  tr -d '\r' <"$report" >"$trace"
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: class=$klass" "$trace")" = 1
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: test=$method" "$trace")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$trace")" = 1
  test "$(grep -Fxc 'OK (1 test)' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_CODE: -1' "$trace" || true)" = 0
  echo "D24_KILL_START live_pid=$kill_pid app_stopped=true same_boot=true actual_write_returned=true"
  run_probe reindex-kill-resume FOREIGN_KILL_PROBE
  echo 'D24_KILL_DIAGNOSTIC_RESULTS safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
  exit
fi
# One batch invocation covers independent subset/all/partial-stop fixtures.
if [[ "$scope" == burst-batch ]]; then
  set +e
  run_probe burst-batch FOREIGN_BURST_BATCH_PROBE
  batch_status=$?
  set -e
  echo "D24_BURST_BATCH_DIAGNOSTIC_RESULTS scope=$scope batch_exit=$batch_status external_samsung=NOT_RUN"
  test "$batch_status" = 0
  exit
fi
# Date batch shares the exact method gate, with a complete ordered trace.
if [[ "$scope" == date-batch ]]; then
  run_probe date-batch FOREIGN_DATE_BATCH_PROBE
  echo 'D24_DATE_BATCH_DIAGNOSTIC_RESULTS all=true partial_stop=true external_samsung=NOT_RUN'
  exit
fi
# Isolate the provider-only hypothesis on its own fresh emulator.
if [[ "$scope" == reindex || "$scope" == reindex-journal ]]; then
  set +e
  run_probe "$scope" FOREIGN_REINDEX_PROBE
  reindex_status=$?
  set -e
  echo "D24_REINDEX_DIAGNOSTIC_RESULTS scope=$scope reindex_exit=$reindex_status external_samsung=NOT_RUN"
  test "$reindex_status" = 0
  exit
fi
# Run both independent fixtures even if one fails. Burst first so a
# potentially outstanding date scanner cannot overlap a later mutation.
set +e
run_probe burst BURST_PROVIDER_PROBE
burst_status=$?
run_probe date DATE_PROVIDER_PROBE
date_status=$?
set -e
echo "D24_DIAGNOSTIC_RESULTS scope=$scope burst_exit=$burst_status date_exit=$date_status external_samsung=NOT_RUN"
test "$burst_status" = 0
test "$date_status" = 0
\n'* ]]
        observed="${observed#* device_changed=true other_evidence_exact=true grant_absent=true journal_retained=true replay_refused=true recovery_verified=false' ]]; then
        expected="$observed"
        outcome='D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=false'
      else
        rebooted=false
        if [[ "$mode" == reindex-recovery-resume ]]; then rebooted=true; fi
        grant=absent
        if [[ "$rebooted" == false && "$observed" == "FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=present peer_grant=absent"$'\n'* ]]; then
          grant=present
        fi
        expected="$(cat <<MARKERS
FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=$grant peer_grant=absent
FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true
FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true
FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=$rebooted external_samsung=NOT_RUN
MARKERS
)"
        test "$observed" = "$expected"
        outcome="D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=true selected_grant=$grant reboot=$rebooted"
      fi
    else
      exit 1
    fi
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex-kill ]]; then
    test "$mode" = reindex-kill-resume
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    first="$(printf '%s\n' "$observed" | head -n 1)"
    [[ "$first" =~ ^FOREIGN_KILL_FENCED\ old_pid=([1-9][0-9]*)\ new_pid=([1-9][0-9]*)\ stage=REINDEX_INTENT\ exact=true\ grants_absent=true\ journal_retained=true\ replay_refused=true$ ]]
    test "${BASH_REMATCH[1]}" = "$kill_pid"
    test "${BASH_REMATCH[2]}" != "$kill_pid"
    expected="$first"$'\n''FOREIGN_KILL_PROBE safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == burst-batch ]]; then
    test "$mode" = burst-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_BURST_BATCH_PREFLIGHT scenario=subset selected=1 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=subset selected=1 verified=1 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=subset durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=subset count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=all selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_BURST_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=all count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=stop selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=stop count=3
FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true
FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == date-batch ]]; then
    test "$mode" = date-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_REPAIR_ACTIVITY_LIFECYCLE stopped_wait=true destruction_cancel=true late_result_isolated=true recreation_isolated=true
FOREIGN_DATE_BATCH_PREFLIGHT scenario=all selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=all count=4
FOREIGN_DATE_BATCH_PREFLIGHT scenario=stop selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=stop count=4
FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true
FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
  elif [[ "$scope" == reindex-journal ]]; then
    test "$mode" = reindex-journal
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_JOURNALED_REINDEX_RESULT result=VERIFIED exact=true unresolved=false
FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex ]]; then
    test "$mode" = reindex
    # Compare complete ordered trace, including contradictory/extra markers.
    # logcat -v brief emits one I/TAG( PID): message per Log.i invocation.
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_REINDEX_DENIAL unchanged=true selected_grant=false peer_grant=false
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_REINDEX_INTENT published_before=true selected_only=true
FOREIGN_REINDEX_RETURN count=1
FOREIGN_REINDEX_READBACK stage=immediate exact=true
FOREIGN_REINDEX_READBACK stage=settled exact=true
FOREIGN_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  else
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=false result=0$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=true result=-1$' "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_EXECUTOR mode=$mode result=VERIFIED$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_PROBE mode=$mode verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true external_samsung=NOT_RUN$" "$trace")" = 1
    if [[ "$mode" == date ]]; then
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=1 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=2 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace")" = 2
    else
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace" || true)" = 0
    fi
  fi
  if [[ -n "$outcome" ]]; then echo "$outcome"; fi
  echo "D24_DIAGNOSTIC_EXECUTED mode=$mode; capability conclusions require actual readback"
)
# Recovery uses independent fresh fixtures on two hosted emulators.
# Distinguish application restart from a full reboot/remount.
if [[ "$scope" == reindex-recovery || "$scope" == reindex-recovery-restart ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  # Explicit subshells keep errexit active even while capturing status.
  set +e
  run_probe reindex-recovery-start FOREIGN_RECOVERY_START
  start_status=$?
  set -e
  test "$start_status" = 0
  if [[ "$scope" == reindex-recovery-restart ]]; then
    adb shell am force-stop "$app"
    set +e
    remaining="$(adb shell pidof "$app" | tr -d '\r')"
    # pipefail retains the pidof exit status; require the explicit not-found code.
    pid_status=$?
    set -e
    test "$pid_status" = 1
    test -z "$remaining"
    test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
    test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
    echo 'D24_RECOVERY_RESTART same_boot=true app_stopped=true'
    resume_mode=reindex-recovery-restart
  else
    adb reboot
    boot_after="$(timeout --signal=TERM --kill-after=10s 240s bash -c '
    set -euo pipefail
    adb wait-for-device
    while :; do
      id="$(adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d "\r" || true)"
      ready="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d "\r" || true)"
      if [[ "$id" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$id" != "$1" && "$ready" == 1 ]]; then
        printf "%s\n" "$id"
        break
      fi
      sleep 2
    done
  ' _ "$boot_before")"
    [[ "$boot_after" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$boot_after" != "$boot_before" ]]
    test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
    echo 'D24_RECOVERY_REBOOT distinct_boot=true boot_completed=true'
    resume_mode=reindex-recovery-resume
  fi
  set +e
  run_probe "$resume_mode" FOREIGN_RECOVERY_PROBE
  resume_status=$?
  set -e
  echo "D24_RECOVERY_DIAGNOSTIC_RESULTS scope=$scope start_exit=$start_status resume_exit=$resume_status external_samsung=NOT_RUN"
  test "$resume_status" = 0
  exit
fi
# Interrupt a live process after actual provider return but before durable
# RETURNED. Synthetic fixture only; normal start success is forbidden.
if [[ "$scope" == reindex-kill ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  adb logcat -c
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly foreign-reindex-kill-start \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" >"$report" 2>&1 &
  instrument_pid=$!
  trap 'kill "$instrument_pid" 2>/dev/null || true; cleanup' EXIT
  kill_pid=""
  deadline=$((SECONDS + 420))
  while (( SECONDS < deadline )); do
    kill -0 "$instrument_pid" 2>/dev/null || break
    adb logcat -d -v brief -s SPC_D24_FOREIGN:I >"$trace"
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    ready="$(printf '%s\n' "$observed" | tail -n 1)"
    if [[ "$ready" =~ ^FOREIGN_KILL_READY\ stage=REINDEX_INTENT\ writes=1\ exact=true\ pid=([1-9][0-9]*)$ ]]; then
      kill_pid="${BASH_REMATCH[1]}"
      break
    fi
    sleep 1
  done
  test -n "$kill_pid"
  expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
MARKERS
)"
  test "$observed" = "$expected"$'\n'"$ready"
  test "$(adb shell pidof "$app" | tr -d '\r')" = "$kill_pid"
  kill -0 "$instrument_pid"
  adb shell am force-stop "$app"
  set +e
  wait "$instrument_pid"
  instrument_status=$?
  remaining="$(adb shell pidof "$app" | tr -d '\r')"
  pid_status=$?
  set -e
  trap cleanup EXIT
  cat "$report"
  test "$instrument_status" != 124
  test "$instrument_status" != 137
  test "$pid_status" = 1
  test -z "$remaining"
  test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
  tr -d '\r' <"$report" >"$trace"
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: class=$klass" "$trace")" = 1
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: test=$method" "$trace")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$trace")" = 1
  test "$(grep -Fxc 'OK (1 test)' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_CODE: -1' "$trace" || true)" = 0
  echo "D24_KILL_START live_pid=$kill_pid app_stopped=true same_boot=true actual_write_returned=true"
  run_probe reindex-kill-resume FOREIGN_KILL_PROBE
  echo 'D24_KILL_DIAGNOSTIC_RESULTS safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
  exit
fi
# One batch invocation covers independent subset/all/partial-stop fixtures.
if [[ "$scope" == burst-batch ]]; then
  set +e
  run_probe burst-batch FOREIGN_BURST_BATCH_PROBE
  batch_status=$?
  set -e
  echo "D24_BURST_BATCH_DIAGNOSTIC_RESULTS scope=$scope batch_exit=$batch_status external_samsung=NOT_RUN"
  test "$batch_status" = 0
  exit
fi
# Date batch shares the exact method gate, with a complete ordered trace.
if [[ "$scope" == date-batch ]]; then
  run_probe date-batch FOREIGN_DATE_BATCH_PROBE
  echo 'D24_DATE_BATCH_DIAGNOSTIC_RESULTS all=true partial_stop=true external_samsung=NOT_RUN'
  exit
fi
# Isolate the provider-only hypothesis on its own fresh emulator.
if [[ "$scope" == reindex || "$scope" == reindex-journal ]]; then
  set +e
  run_probe "$scope" FOREIGN_REINDEX_PROBE
  reindex_status=$?
  set -e
  echo "D24_REINDEX_DIAGNOSTIC_RESULTS scope=$scope reindex_exit=$reindex_status external_samsung=NOT_RUN"
  test "$reindex_status" = 0
  exit
fi
# Run both independent fixtures even if one fails. Burst first so a
# potentially outstanding date scanner cannot overlap a later mutation.
set +e
run_probe burst BURST_PROVIDER_PROBE
burst_status=$?
run_probe date DATE_PROVIDER_PROBE
date_status=$?
set -e
echo "D24_DIAGNOSTIC_RESULTS scope=$scope burst_exit=$burst_status date_exit=$date_status external_samsung=NOT_RUN"
test "$burst_status" = 0
test "$date_status" = 0
\n'}"
      fi
      if [[ "$mode" == reindex-recovery-resume && "$observed" == 'FOREIGN_RECOVERY_REBOOT_FENCED device_changed=true other_evidence_exact=true grant_absent=true journal_retained=true replay_refused=true recovery_verified=false' ]]; then
        expected="$observed"
        outcome='D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=false'
      else
        rebooted=false
        if [[ "$mode" == reindex-recovery-resume ]]; then rebooted=true; fi
        grant=absent
        if [[ "$rebooted" == false && "$observed" == "FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=present peer_grant=absent"$'\n'* ]]; then
          grant=present
        fi
        expected="$(cat <<MARKERS
FOREIGN_RECOVERY_REOPEN exact_returned=true selected_grant=$grant peer_grant=absent
FOREIGN_RECOVERY_REFUSALS intent_legacy_busy_corrupt=true unchanged=true
FOREIGN_RECOVERY_CLOSED terminal=VERIFIED exact_generation=true grant_unchanged=true replay_refused=true explicit_recheck=true stale_guard_refused=true prepared_no_write=true
FOREIGN_RECOVERY_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true reboot_resume=$rebooted external_samsung=NOT_RUN
MARKERS
)"
        test "$observed" = "$expected"
        outcome="D24_RECOVERY_OUTCOME safety_fence=verified recovery_verified=true selected_grant=$grant reboot=$rebooted"
      fi
    else
      exit 1
    fi
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex-kill ]]; then
    test "$mode" = reindex-kill-resume
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    first="$(printf '%s\n' "$observed" | head -n 1)"
    [[ "$first" =~ ^FOREIGN_KILL_FENCED\ old_pid=([1-9][0-9]*)\ new_pid=([1-9][0-9]*)\ stage=REINDEX_INTENT\ exact=true\ grants_absent=true\ journal_retained=true\ replay_refused=true$ ]]
    test "${BASH_REMATCH[1]}" = "$kill_pid"
    test "${BASH_REMATCH[2]}" != "$kill_pid"
    expected="$first"$'\n''FOREIGN_KILL_PROBE safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == burst-batch ]]; then
    test "$mode" = burst-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_BURST_BATCH_PREFLIGHT scenario=subset selected=1 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=subset selected=1 verified=1 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=subset durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=subset count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=all selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_BURST_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=all count=3
FOREIGN_BURST_BATCH_PREFLIGHT scenario=stop selected=2 tracked=3 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_BURST_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_BURST_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_BURST_BATCH_CLEANUP scenario=stop count=3
FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true
FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == date-batch ]]; then
    test "$mode" = date-batch
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_REPAIR_ACTIVITY_LIFECYCLE stopped_wait=true destruction_cancel=true late_result_isolated=true recreation_isolated=true
FOREIGN_DATE_BATCH_PREFLIGHT scenario=all selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=false result=0 bridge=activity
FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=all selected=2 verified=2 not_run=0 stop=COMPLETE exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=all durable=2 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=all count=4
FOREIGN_DATE_BATCH_PREFLIGHT scenario=stop selected=2 tracked=4 exact=true
FOREIGN_ANDROID_CONSENT approve=true result=-1 bridge=activity
FOREIGN_DATE_BATCH_RESULT scenario=stop selected=2 verified=1 not_run=1 stop=REVIEW_CHANGED exact=true selected_grants_only=true replay_refused=true
FOREIGN_DATE_BATCH_REOPEN scenario=stop durable=1 replay_refused=true
FOREIGN_DATE_BATCH_CLEANUP scenario=stop count=4
FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true
FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
  elif [[ "$scope" == reindex-journal ]]; then
    test "$mode" = reindex-journal
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_JOURNALED_REINDEX_RESULT result=VERIFIED exact=true unresolved=false
FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true
FOREIGN_JOURNALED_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  elif [[ "$scope" == reindex ]]; then
    test "$mode" = reindex
    # Compare complete ordered trace, including contradictory/extra markers.
    # logcat -v brief emits one I/TAG( PID): message per Log.i invocation.
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_REINDEX_DENIAL unchanged=true selected_grant=false peer_grant=false
FOREIGN_ANDROID_CONSENT approve=true result=-1
FOREIGN_REINDEX_INTENT published_before=true selected_only=true
FOREIGN_REINDEX_RETURN count=1
FOREIGN_REINDEX_READBACK stage=immediate exact=true
FOREIGN_REINDEX_READBACK stage=settled exact=true
FOREIGN_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN
MARKERS
)"
    test "$observed" = "$expected"
    test "$(grep '^INSTRUMENTATION_STATUS_CODE:' "$report")" = $'INSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS_CODE: 0'
  else
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=false result=0$' "$trace")" = 1
    test "$(grep -c 'FOREIGN_ANDROID_CONSENT approve=true result=-1$' "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_DENIAL no_journal=true bytes_unchanged=true replay_rejected=true mode=$mode$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_EXECUTOR mode=$mode result=VERIFIED$" "$trace")" = 1
    test "$(grep -c "FOREIGN_REPAIR_PROBE mode=$mode verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true external_samsung=NOT_RUN$" "$trace")" = 1
    if [[ "$mode" == date ]]; then
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=1 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT stage=2 result=VERIFIED$' "$trace")" = 1
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace")" = 2
    else
      test "$(grep -c 'FOREIGN_TIMESTAMP_ATTEMPT ' "$trace" || true)" = 0
    fi
  fi
  if [[ -n "$outcome" ]]; then echo "$outcome"; fi
  echo "D24_DIAGNOSTIC_EXECUTED mode=$mode; capability conclusions require actual readback"
)
# Recovery uses independent fresh fixtures on two hosted emulators.
# Distinguish application restart from a full reboot/remount.
if [[ "$scope" == reindex-recovery || "$scope" == reindex-recovery-restart ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  # Explicit subshells keep errexit active even while capturing status.
  set +e
  run_probe reindex-recovery-start FOREIGN_RECOVERY_START
  start_status=$?
  set -e
  test "$start_status" = 0
  if [[ "$scope" == reindex-recovery-restart ]]; then
    adb shell am force-stop "$app"
    set +e
    remaining="$(adb shell pidof "$app" | tr -d '\r')"
    # pipefail retains the pidof exit status; require the explicit not-found code.
    pid_status=$?
    set -e
    test "$pid_status" = 1
    test -z "$remaining"
    test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
    test "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1
    echo 'D24_RECOVERY_RESTART same_boot=true app_stopped=true'
    resume_mode=reindex-recovery-restart
  else
    adb reboot
    boot_after="$(timeout --signal=TERM --kill-after=10s 240s bash -c '
    set -euo pipefail
    adb wait-for-device
    while :; do
      id="$(adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d "\r" || true)"
      ready="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d "\r" || true)"
      if [[ "$id" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$id" != "$1" && "$ready" == 1 ]]; then
        printf "%s\n" "$id"
        break
      fi
      sleep 2
    done
  ' _ "$boot_before")"
    [[ "$boot_after" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ && "$boot_after" != "$boot_before" ]]
    test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 37
    echo 'D24_RECOVERY_REBOOT distinct_boot=true boot_completed=true'
    resume_mode=reindex-recovery-resume
  fi
  set +e
  run_probe "$resume_mode" FOREIGN_RECOVERY_PROBE
  resume_status=$?
  set -e
  echo "D24_RECOVERY_DIAGNOSTIC_RESULTS scope=$scope start_exit=$start_status resume_exit=$resume_status external_samsung=NOT_RUN"
  test "$resume_status" = 0
  exit
fi
# Interrupt a live process after actual provider return but before durable
# RETURNED. Synthetic fixture only; normal start success is forbidden.
if [[ "$scope" == reindex-kill ]]; then
  boot_before="$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')"
  [[ "$boot_before" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]
  adb logcat -c
  timeout --signal=TERM --kill-after=20s 8m adb shell am instrument -w -r \
    -e class "$klass#$method" -e spcRepairProbeOnly foreign-reindex-kill-start \
    "$app.test/androidx.test.runner.AndroidJUnitRunner" >"$report" 2>&1 &
  instrument_pid=$!
  trap 'kill "$instrument_pid" 2>/dev/null || true; cleanup' EXIT
  kill_pid=""
  deadline=$((SECONDS + 420))
  while (( SECONDS < deadline )); do
    kill -0 "$instrument_pid" 2>/dev/null || break
    adb logcat -d -v brief -s SPC_D24_FOREIGN:I >"$trace"
    observed="$(sed -nE 's@^I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)$@\1@p' "$trace")"
    ready="$(printf '%s\n' "$observed" | tail -n 1)"
    if [[ "$ready" =~ ^FOREIGN_KILL_READY\ stage=REINDEX_INTENT\ writes=1\ exact=true\ pid=([1-9][0-9]*)$ ]]; then
      kill_pid="${BASH_REMATCH[1]}"
      break
    fi
    sleep 1
  done
  test -n "$kill_pid"
  expected="$(cat <<'MARKERS'
FOREIGN_ANDROID_CONSENT approve=false result=0
FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true
FOREIGN_ANDROID_CONSENT approve=true result=-1
MARKERS
)"
  test "$observed" = "$expected"$'\n'"$ready"
  test "$(adb shell pidof "$app" | tr -d '\r')" = "$kill_pid"
  kill -0 "$instrument_pid"
  adb shell am force-stop "$app"
  set +e
  wait "$instrument_pid"
  instrument_status=$?
  remaining="$(adb shell pidof "$app" | tr -d '\r')"
  pid_status=$?
  set -e
  trap cleanup EXIT
  cat "$report"
  test "$instrument_status" != 124
  test "$instrument_status" != 137
  test "$pid_status" = 1
  test -z "$remaining"
  test "$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')" = "$boot_before"
  tr -d '\r' <"$report" >"$trace"
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: class=$klass" "$trace")" = 1
  test "$(grep -Fxc "INSTRUMENTATION_STATUS: test=$method" "$trace")" = 1
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 1' "$trace")" = 1
  test "$(grep -Fxc 'OK (1 test)' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_STATUS_CODE: 0' "$trace" || true)" = 0
  test "$(grep -Fxc 'INSTRUMENTATION_CODE: -1' "$trace" || true)" = 0
  echo "D24_KILL_START live_pid=$kill_pid app_stopped=true same_boot=true actual_write_returned=true"
  run_probe reindex-kill-resume FOREIGN_KILL_PROBE
  echo 'D24_KILL_DIAGNOSTIC_RESULTS safety_fence=true recovery_verified=false external_samsung=NOT_RUN'
  exit
fi
# One batch invocation covers independent subset/all/partial-stop fixtures.
if [[ "$scope" == burst-batch ]]; then
  set +e
  run_probe burst-batch FOREIGN_BURST_BATCH_PROBE
  batch_status=$?
  set -e
  echo "D24_BURST_BATCH_DIAGNOSTIC_RESULTS scope=$scope batch_exit=$batch_status external_samsung=NOT_RUN"
  test "$batch_status" = 0
  exit
fi
# Date batch shares the exact method gate, with a complete ordered trace.
if [[ "$scope" == date-batch ]]; then
  run_probe date-batch FOREIGN_DATE_BATCH_PROBE
  echo 'D24_DATE_BATCH_DIAGNOSTIC_RESULTS all=true partial_stop=true external_samsung=NOT_RUN'
  exit
fi
# Isolate the provider-only hypothesis on its own fresh emulator.
if [[ "$scope" == reindex || "$scope" == reindex-journal ]]; then
  set +e
  run_probe "$scope" FOREIGN_REINDEX_PROBE
  reindex_status=$?
  set -e
  echo "D24_REINDEX_DIAGNOSTIC_RESULTS scope=$scope reindex_exit=$reindex_status external_samsung=NOT_RUN"
  test "$reindex_status" = 0
  exit
fi
# Run both independent fixtures even if one fails. Burst first so a
# potentially outstanding date scanner cannot overlap a later mutation.
set +e
run_probe burst BURST_PROVIDER_PROBE
burst_status=$?
run_probe date DATE_PROVIDER_PROBE
date_status=$?
set -e
echo "D24_DIAGNOSTIC_RESULTS scope=$scope burst_exit=$burst_status date_exit=$date_status external_samsung=NOT_RUN"
test "$burst_status" = 0
test "$date_status" = 0
