"""Mock ADB for the new batch and live interruption host gates; never Android evidence."""
import concurrent.futures
import os
from pathlib import Path
import subprocess
import tempfile

HOST = Path(__file__).resolve().with_name('run-d24-repair-probe.sh')
ALLOW = 'FOREIGN_ANDROID_CONSENT approve=true result=-1'
DENY = 'FOREIGN_ANDROID_CONSENT approve=false result=0'
BURST = []
for scenario, selected, verified, stop in [('subset', 1, 1, 'COMPLETE'), ('all', 2, 2, 'COMPLETE'), ('stop', 2, 1, 'REVIEW_CHANGED'), ('user-stop', 2, 1, 'USER_STOPPED')]:
    BURST.append(f'FOREIGN_BURST_BATCH_PREFLIGHT scenario={scenario} selected={selected} tracked=3 exact=true')
    if scenario == 'all':
        BURST.extend([DENY + ' bridge=activity', 'FOREIGN_BURST_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true'])
    BURST.extend([ALLOW + ' bridge=activity', f'FOREIGN_BURST_BATCH_RESULT scenario={scenario} selected={selected} verified={verified} not_run={selected-verified} stop={stop} exact=true selected_grants_only=true replay_refused=true', f'FOREIGN_BURST_BATCH_REOPEN scenario={scenario} durable={verified} replay_refused=true', f'FOREIGN_BURST_BATCH_CLEANUP scenario={scenario} count=3'])
BURST.append('FOREIGN_BURST_STOP_UI actual_click=true stale_token_refused=true no_write=true no_journal=true exact=true')
BURST.append('FOREIGN_BURST_MAIN_UI cancelled_review=true denial_unchanged=true explicit_reselection=true selected_verified=1 peers_unchanged=2 journal_verified=1 external_samsung=NOT_RUN recovery_gate=true compare_available=true post_rename_no_group=true relaunch_separate_cards=3')
BURST.append('FOREIGN_BURST_BATCH_PROBE subset=true all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN')
DATE = ['FOREIGN_REPAIR_ACTIVITY_LIFECYCLE stopped_wait=true destruction_cancel=true late_result_isolated=true recreation_isolated=true']
for scenario, verified, stop in [('all', 2, 'COMPLETE'), ('stop', 1, 'REVIEW_CHANGED'), ('user-stop', 1, 'USER_STOPPED')]:
    DATE.append(f'FOREIGN_DATE_BATCH_PREFLIGHT scenario={scenario} selected=2 tracked=4 exact=true')
    if scenario == 'all':
        DATE.extend([DENY + ' bridge=activity', 'FOREIGN_DATE_BATCH_DENIAL scenario=all unchanged=true no_journal=true replay_refused=true'])
    DATE.extend([ALLOW + ' bridge=activity', f'FOREIGN_DATE_BATCH_RESULT scenario={scenario} selected=2 verified={verified} not_run={2-verified} stop={stop} exact=true selected_grants_only=true replay_refused=true', f'FOREIGN_DATE_BATCH_REOPEN scenario={scenario} durable={verified} replay_refused=true', f'FOREIGN_DATE_BATCH_CLEANUP scenario={scenario} count=4'])
DATE.append('FOREIGN_DATE_STOP_UI actual_click=true stale_token_refused=true no_write=true no_journal=true exact=true')
DATE.extend(['FOREIGN_DATE_MAIN_UI recreate_review=true denial_unchanged=true explicit_rescan=true selected_verified=2 peers_unchanged=2 journal_verified=2 recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true relaunch_actual_dates=true', 'FOREIGN_DATE_BATCH_PROBE all=true partial_stop=true real_consent=true bytes_dates_peers_preserved=true durable=true external_samsung=NOT_RUN'])
# Synthetic markers: these are host verifier fixtures, not Android measurements.
D26_REFUSED = 'D26_DATE_PREPARATION_REFUSED mixed=true protected=true cancelled_preview=true cancelled_reservation=true unchanged=true'
D26_LARGE = 'D26_DATE_PREPARATION_LARGE selected=50 extra=1 bytes=12345 scan_ms=5 preview_ms=10 request_ms=15 native_dispatched=false unchanged=true scope_checked=true'
DATE.extend([D26_REFUSED, D26_LARGE])
START = [DENY, 'FOREIGN_RECOVERY_DENIAL unchanged=true no_journal=true', ALLOW, 'FOREIGN_KILL_READY stage=REINDEX_INTENT writes=1 exact=true pid=123']
RESUME = ['FOREIGN_KILL_FENCED old_pid=123 new_pid=456 stage=REINDEX_INTENT exact=true grants_absent=true journal_retained=true replay_refused=true', 'FOREIGN_KILL_PROBE safety_fence=true recovery_verified=false external_samsung=NOT_RUN']
ADB = r'''#!/usr/bin/env bash
set -eu
printf '%s\n' "$*" >> "$MOCK_DIR/calls"
case "$*" in
  'shell getprop ro.build.version.sdk') echo 37 ;;
  'shell getprop ro.build.fingerprint') echo mock ;;
  'shell cat /proc/sys/kernel/random/boot_id') cat "$MOCK_DIR/boot" ;;
  'shell pm list packages '*|'install '*|'shell pm grant '*) ;;
  'shell pidof '*)
    if [[ ! -f "$MOCK_DIR/stopped" ]]; then
      if [[ "$MOCK_FAULT" == wrong-pid ]]; then echo 999; else echo 123; fi
    elif [[ "$MOCK_FAULT" == still-running ]]; then echo 123
    elif [[ "$MOCK_FAULT" == pid-error ]]; then exit 2
    else exit 1; fi ;;
  'shell am force-stop '*)
    touch "$MOCK_DIR/stopped"
    if [[ "$MOCK_FAULT" == boot-change ]]; then echo bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb > "$MOCK_DIR/boot"; fi
    [[ "$MOCK_FAULT" != force-stop ]] ;;
  'shell am instrument '*)
    while (($#)); do
      case "$1" in class) shift; klass="${1%#*}"; method="${1#*#}";; spcRepairProbeOnly) shift; mode="$1";; esac
      shift
    done
    printf '%s\n' "$mode" > "$MOCK_DIR/phase"
    status() { printf 'INSTRUMENTATION_STATUS: class=%s\nINSTRUMENTATION_STATUS: test=%s\nINSTRUMENTATION_STATUS_CODE: %s\n' "$klass" "$method" "$1"; }
    status 1
    if [[ "$mode" == foreign-reindex-kill-start ]]; then
      if [[ "$MOCK_FAULT" == early-exit ]]; then exit 1; fi
      for _ in {1..100}; do [[ ! -f "$MOCK_DIR/stopped" ]] || break; sleep 0.05; done
      [[ -f "$MOCK_DIR/stopped" ]] || exit 124
      case "$MOCK_FAULT" in
        normal-success) status 0; printf 'OK (1 test)\nINSTRUMENTATION_CODE: -1\n';;
        start-timeout) exit 124;;
        start-killed) exit 137;;
        *) echo 'INSTRUMENTATION_CODE: 0';;
      esac
    else
      status 0
      if [[ "$MOCK_FAULT" == extra-status ]]; then echo 'INSTRUMENTATION_STATUS_CODE: -2'; fi
      printf 'OK (1 test)\nINSTRUMENTATION_CODE: -1\n'
      [[ "$MOCK_FAULT" != test-exit ]] || exit 1
    fi ;;
  'logcat -c') rm -f "$MOCK_DIR/phase" ;;
  'logcat -d '*)
    if [[ -f "$MOCK_DIR/phase" ]]; then
      phase=$(cat "$MOCK_DIR/phase")
      while IFS= read -r line; do printf 'I/SPC_D24_FOREIGN( 123): %s\n' "$line"; done < "$MOCK_DIR/$phase"
    fi ;;
  *) exit 99 ;;
esac
'''


def run(case):
    name, scope, burst, start, resume, fault, ok, force, resumes = case
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        (d / 'calls').touch()
        (d / 'boot').write_text('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa\n')
        for phase, lines in [('foreign-burst-batch', burst), ('foreign-date-batch', burst), ('foreign-reindex-kill-start', start), ('foreign-reindex-kill-resume', resume)]:
            (d / phase).write_text(''.join(line + '\n' for line in lines))
        adb = d / 'adb'
        adb.write_text(ADB)
        adb.chmod(0o755)
        env = dict(os.environ, PATH=f'{d}:{os.environ["PATH"]}', MOCK_DIR=str(d), MOCK_FAULT=fault, RUNNER_ENVIRONMENT='github-hosted', SPC_D24_SCOPE=scope)
        proc = subprocess.run(['bash', str(HOST)], cwd=d, env=env, capture_output=True, text=True, timeout=15)
        calls = (d / 'calls').read_text().splitlines()
        invocations = [line.split()[line.split().index('spcRepairProbeOnly')+1] for line in calls if line.startswith('shell am instrument ')]
        expected = ['foreign-' + scope] if scope in ('burst-batch', 'date-batch') else ['foreign-reindex-kill-start'] + (['foreign-reindex-kill-resume'] if resumes else [])
        assert invocations == expected, (name, invocations, expected, proc.stdout, proc.stderr)
        assert sum(line.startswith('shell am force-stop ') for line in calls) == force, (name, calls)
        assert (proc.returncode == 0) == ok, (name, proc.returncode, proc.stdout, proc.stderr)
        assert ('D24_KILL_DIAGNOSTIC_RESULTS safety_fence=true recovery_verified=false' in proc.stdout) == (ok and scope == 'reindex-kill'), (name, proc.stdout)
        assert ('D24_DIAGNOSTIC_EXECUTED mode=burst-batch;' in proc.stdout) == (ok and scope == 'burst-batch'), (name, proc.stdout)
        assert ('D24_DIAGNOSTIC_EXECUTED mode=date-batch;' in proc.stdout) == (ok and scope == 'date-batch'), (name, proc.stdout)
    return name


def main():
    cases = []
    def batch(name, lines=BURST, fault='', ok=False):
        cases.append(('batch-' + name, 'burst-batch', lines, START, RESUME, fault, ok, 0, False))
    def kill(name, start=START, resume=RESUME, fault='', ok=False, force=1, resumes=False):
        cases.append(('kill-' + name, 'reindex-kill', BURST, start, resume, fault, ok, force, resumes))
    def date(name, lines=DATE, fault='', ok=False):
        cases.append(('date-' + name, 'date-batch', lines, START, RESUME, fault, ok, 0, False))
    batch('positive', ok=True)
    date('positive', ok=True)
    kill('positive', ok=True, resumes=True)
    for i, line in enumerate(DATE):
        for kind, modified in [('missing', DATE[:i]+DATE[i+1:]), ('duplicate', DATE[:i]+[line]+DATE[i:]), ('wrong', DATE[:i]+[line+' wrong=true']+DATE[i+1:])]:
            date(f'{kind}-{i}', modified)
    # The per-line loop also checks missing, duplicate and malformed D26 markers.
    date('legacy-no-d26', [line for line in DATE if not line.startswith('D26_DATE_PREPARATION_')])
    for field, bad in [('selected=50', 'selected=49'), ('extra=1', 'extra=0'), ('bytes=12345', 'bytes=0'), ('scan_ms=5', 'scan_ms=-1'), ('preview_ms=10', 'preview_ms=-1'), ('request_ms=15', 'request_ms=-1'), ('native_dispatched=false', 'native_dispatched=true'), ('unchanged=true', 'unchanged=false'), ('scope_checked=true', 'scope_checked=false')]:
        date('bad-' + field, [line.replace(field, bad) if line == D26_LARGE else line for line in DATE])
    for field in ('mixed', 'protected', 'cancelled_preview', 'cancelled_reservation', 'unchanged'):
        date('refusal-' + field, [line.replace(field+'=true', field+'=false') if line == D26_REFUSED else line for line in DATE])
    date('unexpected-marker', DATE+['D26_DATE_PREPARATION_UNEXPECTED'])
    date('reordered', list(reversed(DATE)))
    date('legacy-consent', [line.replace(' bridge=activity', '') for line in DATE])
    date('legacy-main-ui', [line.replace(' recovery_gate=true unrelated_review_undo=true post_repair_rescan=true cross_route_retained=true relaunch_actual_dates=true', '') for line in DATE])
    date('missing-relaunch', [line.replace(' relaunch_actual_dates=true', '') for line in DATE])
    date('false-relaunch', [line.replace(' relaunch_actual_dates=true', ' relaunch_actual_dates=false') for line in DATE])
    for fault in ['extra-status', 'test-exit']:
        date(fault, fault=fault)
    for i, line in enumerate(BURST):
        for kind, modified in [('missing', BURST[:i]+BURST[i+1:]), ('duplicate', BURST[:i]+[line]+BURST[i:]), ('wrong', BURST[:i]+[line+' wrong=true']+BURST[i+1:])]:
            batch(f'{kind}-{i}', modified)
    batch('reordered', list(reversed(BURST)))
    batch('legacy-main-ui', [line.replace(' recovery_gate=true compare_available=true post_rename_no_group=true relaunch_separate_cards=3', '') for line in BURST])
    batch('missing-relaunch', [line.replace(' relaunch_separate_cards=3', '') for line in BURST])
    batch('wrong-relaunch-count', [line.replace(' relaunch_separate_cards=3', ' relaunch_separate_cards=2') for line in BURST])
    for fault in ['extra-status', 'test-exit']:
        batch(fault, fault=fault)
        kill(fault, fault=fault, resumes=True)
    for fault in ['wrong-pid', 'early-exit']:
        kill(fault, fault=fault, force=0)
    for fault in ['force-stop', 'still-running', 'pid-error', 'boot-change', 'normal-success', 'start-timeout', 'start-killed']:
        kill(fault, fault=fault)
    kill('duplicate-start', start=START[:1]+START, force=0)
    kill('missing-denial', start=START[1:], force=0)
    kill('wrong-old-pid', resume=[RESUME[0].replace('old_pid=123', 'old_pid=999'), RESUME[1]], resumes=True)
    kill('same-pid', resume=[RESUME[0].replace('new_pid=456', 'new_pid=123'), RESUME[1]], resumes=True)
    kill('false-recovery', resume=[RESUME[0], RESUME[1].replace('recovery_verified=false', 'recovery_verified=true')], resumes=True)
    kill('duplicate-resume', resume=RESUME+RESUME, resumes=True)
    kill('missing-resume', resume=RESUME[:1], resumes=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(run, cases))
    assert len(set(results)) == len(cases)
    print(f'D24_BATCH_KILL_HOST_CASES passed={len(results)} positive={sum(c[6] for c in cases)} negative={sum(not c[6] for c in cases)}')


if __name__ == '__main__':
    main()
