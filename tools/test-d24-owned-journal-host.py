"""Mock the complete owned and journaled host invocations, not Android."""
import os
import runpy
import subprocess
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
HOST = HERE / 'run-d24-repair-probe.sh'
FIXTURES = runpy.run_path(str(HERE / 'test-d24-owned-trace.py'))
BURST, DATE = FIXTURES['B'], FIXTURES['D']
JOURNAL = [
    'FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true',
    'FOREIGN_ANDROID_CONSENT approve=false result=0',
    'FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true',
    'FOREIGN_ANDROID_CONSENT approve=true result=-1',
    'FOREIGN_JOURNALED_REINDEX_RESULT result=VERIFIED exact=true unresolved=false',
    'FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true',
    'FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true',
    'FOREIGN_JOURNALED_REINDEX_PROBE verified=true real_consent=true selected_only=true bytes_unchanged=true mtime_preserved=true publication_preserved=true external_samsung=NOT_RUN',
]
ADB = r'''#!/usr/bin/env bash
set -eu
printf '%s\n' "$*" >> "$MOCK_DIR/calls"
case "$*" in
  'shell getprop ro.build.version.sdk') echo 37 ;;
  'shell getprop ro.build.fingerprint') echo mock ;;
  'shell pm list packages '*|'install '*|'shell pm grant '*) ;;
  'shell am instrument '*)
    while (($#)); do
      case "$1" in class) shift; klass="${1%#*}"; method="${1#*#}";; spcRepairProbeOnly) shift; mode="$1";; esac
      shift
    done
    printf '%s\n' "$mode" > "$MOCK_DIR/phase"
    identity() { printf 'INSTRUMENTATION_STATUS: class=%s\nINSTRUMENTATION_STATUS: test=%s\n' "$klass" "$method"; }
    identity
    if [[ "$MOCK_FAULT" == "$mode-misassociated" ]]; then
      printf 'INSTRUMENTATION_STATUS: class=%s\nINSTRUMENTATION_STATUS_CODE: 1\nINSTRUMENTATION_STATUS: test=%s\n' "$klass" "$method"
    else
      printf 'INSTRUMENTATION_STATUS_CODE: 1\n'; identity
    fi
    printf 'INSTRUMENTATION_STATUS_CODE: 0\nOK (1 test)\nINSTRUMENTATION_CODE: -1\n'
    [[ "$MOCK_FAULT" != "$mode-exit" ]] ;;
  'logcat -c') rm -f "$MOCK_DIR/phase" ;;
  'logcat -d '*)
    phase=$(cat "$MOCK_DIR/phase")
    tag=SPC_D24_PROBE
    if [[ "$phase" == foreign-* ]]; then tag=SPC_D24_FOREIGN; fi
    while IFS= read -r line; do printf 'I/%s( 123): %s\n' "$tag" "$line"; done < "$MOCK_DIR/$phase" ;;
  *) exit 99 ;;
esac
'''


def run(scope, burst=BURST, date=DATE, journal=JOURNAL, fault='', passed=()):
    with tempfile.TemporaryDirectory() as tmp:
        d = Path(tmp)
        (d / 'calls').touch()
        for mode, lines in [('burst', burst), ('date', date), ('foreign-reindex-journal', journal)]:
            (d / mode).write_text(''.join(line + '\n' for line in lines))
        adb = d / 'adb'
        adb.write_text(ADB)
        adb.chmod(0o755)
        env = dict(os.environ, PATH=f'{d}:{os.environ["PATH"]}', MOCK_DIR=str(d), MOCK_FAULT=fault,
                   RUNNER_ENVIRONMENT='github-hosted', SPC_D24_SCOPE=scope)
        proc = subprocess.run(['bash', str(HOST)], cwd=d, env=env, capture_output=True, text=True, timeout=15)
        calls = (d / 'calls').read_text().splitlines()
        modes = [line.split()[line.split().index('spcRepairProbeOnly')+1]
                 for line in calls if line.startswith('shell am instrument ')]
        expected = ['burst', 'date'] if scope == 'owned' else ['foreign-reindex-journal']
        assert modes == expected, (modes, expected, proc.stdout, proc.stderr)
        assert sum('m06fixture-debug.apk' in line for line in calls) == int(scope != 'owned'), calls
        observed = [line.split('mode=')[1].split(';')[0] for line in proc.stdout.splitlines()
                    if line.startswith('D24_DIAGNOSTIC_EXECUTED mode=')]
        assert observed == list(passed), (observed, passed, proc.stdout, proc.stderr)
        assert (proc.returncode == 0) == (len(passed) == len(expected)), (proc.returncode, proc.stdout, proc.stderr)


class HostIntegrationTest(unittest.TestCase):
    def test_owned(self):
        run('owned', passed=('burst', 'date'))
        run('owned', burst=BURST[:-1]+[BURST[-1].replace('dates_preserved=true', 'dates_preserved=false')], passed=('date',))
        run('owned', date=DATE[:-1]+[DATE[-1].replace('exact_correction=true', 'exact_correction=false')], passed=('burst',))
        run('owned', fault='burst-misassociated', passed=('date',))

    def test_journal(self):
        run('reindex-journal', passed=('reindex-journal',))
        run('reindex-journal', journal=JOURNAL + ['FOREIGN_EXTRA contradictory=true'])
        run('reindex-journal', fault='foreign-reindex-journal-misassociated')
        run('reindex-journal', fault='foreign-reindex-journal-exit')


if __name__ == '__main__':
    unittest.main()
