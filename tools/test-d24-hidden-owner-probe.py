#!/usr/bin/env python3
"""Exercise the exact host gates with a mock ADB call boundary, not Android."""
import contextlib
import importlib.util
import io
import os
from pathlib import Path
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location('probe', Path(__file__).with_name('run-d24-hidden-owner-probe.py'))
p = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(p)
FOLDER = 'Pictures/SPCD24Foreign_123/'
SELECTED = 'content://media/external_primary/images/media/17'
PEER = 'content://media/external_primary/images/media/18'
DATA = dict(owner=p.OWNER, selected=SELECTED, peer=PEER, folder=FOLDER)


def bundle(**fields):
    return 'Result: Bundle[{' + ', '.join(f'{k}={v}' for k, v in fields.items()) + '}]'


def report():
    return '\n'.join([f'INSTRUMENTATION_STATUS: class={p.CLASS}', f'INSTRUMENTATION_STATUS: test={p.METHOD}',
                      'INSTRUMENTATION_STATUS_CODE: 1', f'INSTRUMENTATION_STATUS: class={p.CLASS}',
                      f'INSTRUMENTATION_STATUS: test={p.METHOD}', 'INSTRUMENTATION_STATUS_CODE: 0',
                      'OK (1 test)', 'INSTRUMENTATION_CODE: -1'])


def marker(package='false', provider='false', owner='false', preview=None):
    return ('I/SPC_D24_FOREIGN( 123): FOREIGN_HIDDEN_OWNER_PROBE '
            f'package_visible={package} provider_visible={provider} owner_visible={owner} '
            f'preview_eligible={owner if preview is None else preview} unchanged=true '
            'no_grants=true no_journal=true actual_write=NOT_RUN')


class MockAdb:
    def __init__(self, fail=None, trace=None, exercise_write=False):
        self.fail = fail
        self.exercise_write = exercise_write
        self.trace = trace or marker()
        self.calls = []
        self.package_reads = 0
        self.owner_reads = 0

    def __call__(self, *args, timeout=60):
        self.calls.append(args)
        if args == ('shell', 'getprop', 'ro.build.version.sdk'):
            return '36' if self.fail == 'sdk' else '37'
        if args == ('shell', 'pm', 'list', 'packages', '-U'):
            self.package_reads += 1
            base = 'package:android uid:1000'
            if self.package_reads == 1:
                return base + ('\npackage:' + p.APP + ' uid:10001' if self.fail == 'dirty' else '')
            owner_uid = 10001 if self.fail == 'same-uid' else 10003
            return base + f'\npackage:{p.APP} uid:10001\npackage:{p.APP}.test uid:10002\npackage:{p.OWNER} uid:{owner_uid}' + (
                f'\npackage:{p.NORMAL} uid:10004' if self.fail == 'normal' else '')
        if args[0] == 'install' or args[:3] == ('shell', 'pm', 'grant') or args == ('logcat', '-c'):
            return ''
        if args[:3] == ('shell', 'content', 'call'):
            assert args[4] == 'content://' + p.OWNER
            method, arg = args[6], args[8]
            if method == 'createHiddenOwnerRepairFixtures':
                assert arg == 'reindex'
                return bundle(**(DATA | {'peer': SELECTED} if self.fail == 'seed' else DATA))
            if method == 'verifyHiddenOwnerRepairFixture':
                self.owner_reads += 1
                kind = 'selected' if arg == SELECTED else 'peer'
                assert arg == DATA[kind]
                owner = 'wrong' if self.fail == 'pre-owner' and self.owner_reads == 1 or self.fail == 'post-owner' and self.owner_reads == 3 else p.OWNER
                return bundle(owner=owner, uri=arg, folder=FOLDER,
                              name='date_probe.jpg' if kind == 'selected' else 'reindex_peer.jpg')
            if method == 'cleanup':
                return bundle(deleted='0' if self.fail == 'cleanup' else '1')
        if args[:3] == ('shell', 'am', 'instrument'):
            assert args[args.index('spcHiddenSelected')+1] == SELECTED
            assert args[args.index('spcHiddenPeer')+1] == PEER
            assert args[args.index('spcHiddenFolder')+1] == FOLDER
            assert args[args.index('spcRepairProbeOnly')+1] == p.MODE + ('-write' if self.exercise_write else '')
            if self.fail == 'instrument-exit':
                raise RuntimeError('instrumentation exit')
            return report().replace('OK (1 test)', 'FAILURES!!!') if self.fail == 'instrument-report' else report()
        if args[:2] == ('logcat', '-d'):
            return self.trace
        raise AssertionError(args)

    def methods(self):
        return [a[6] for a in self.calls if a[:3] == ('shell', 'content', 'call')]

    def instruments(self):
        return sum(a[:3] == ('shell', 'am', 'instrument') for a in self.calls)


class Tests(unittest.TestCase):
    def test_seed(self):
        self.assertEqual(p.seed(bundle(**DATA)), DATA)
        for change in ({'owner': 'wrong'}, {'folder': 'Pictures/user/'}, {'selected': PEER},
                       {'selected': 'content://media/external/images/media/17'}, {'selected': SELECTED+'/x'},
                       {'selected': SELECTED.replace('/17', '/0')}, {'peer': 'file:///x'}):
            with self.subTest(change=change), self.assertRaises(RuntimeError):
                p.seed(bundle(**(DATA | change)))
        for raw in ('', 'Error: Bundle[{}]', bundle(**DATA)[:-1], bundle(**DATA, unexpected='x'),
                    bundle(**DATA).replace('owner=', 'selected='), bundle(owner=p.OWNER)):
            with self.subTest(raw=raw), self.assertRaises(RuntimeError):
                p.seed(raw)

    def test_packages(self):
        self.assertEqual(p.packages('package:android uid:1000'), {'android': 1000})
        for raw in ('package:android', 'package:android uid:abc', 'package:android uid:1000\npackage:android uid:1001'):
            with self.subTest(raw=raw), self.assertRaises(RuntimeError):
                p.packages(raw)

    def test_result(self):
        for owner in ('false', 'true'):
            for package in ('false', 'true'):
                for provider in ('false', 'true'):
                    with self.subTest(owner=owner, package=package, provider=provider):
                        self.assertIn(f'owner_visible={owner} preview_eligible={owner}', p.result(report(), marker(package, provider, owner)))
        for trace in ('', marker()+'\n'+marker(), marker(preview='true'), marker().replace('no_grants=true', 'no_grants=false'),
                      marker().replace('unchanged=true', 'unchanged=false'), marker().replace('no_journal=true', 'no_journal=false'),
                      marker().replace('actual_write=NOT_RUN', 'actual_write=PASS'), marker()+'\nI/SPC_D24_FOREIGN( 123): FOREIGN_EXTRA'):
            with self.subTest(trace=trace), self.assertRaises(RuntimeError):
                p.result(report(), trace)
        for raw in (report().replace('OK (1 test)', 'OK (2 tests)'), report()+'\nOK (1 test)',
                    report().replace('STATUS_CODE: 0', 'STATUS_CODE: -2'), report().replace(p.METHOD, 'other'),
                    report()+'\nINSTRUMENTATION_STATUS: stack=bad', report()+'\nINSTRUMENTATION_FAILED: x',
                    report().replace('INSTRUMENTATION_CODE: -1', 'INSTRUMENTATION_CODE: 0')):
            with self.subTest(raw=raw), self.assertRaises(RuntimeError):
                p.result(raw, marker())

    def test_shared_method_gate_refuses_misassociated_and_contradictory_evidence(self):
        c = f'INSTRUMENTATION_STATUS: class={p.CLASS}'
        t = f'INSTRUMENTATION_STATUS: test={p.METHOD}'
        start = 'INSTRUMENTATION_STATUS_CODE: 1'
        finish = 'INSTRUMENTATION_STATUS_CODE: 0'
        summary = 'OK (1 test)'
        terminal = 'INSTRUMENTATION_CODE: -1'
        for bad in ([c, c, t, start, t, finish, summary, terminal],
                    [c, t, start, finish, c, t, summary, terminal],
                    [c, t, start, c, t, finish, terminal, summary],
                    report().splitlines() + ['FAILURES!!!'],
                    report().splitlines() + ['INSTRUMENTATION_ABORTED: runner']):
            with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                p.result('\n'.join(bad), marker())

    def test_run_success(self):
        for trace in (marker(), marker('false', 'false', 'true'), marker('true', 'true', 'true')):
            mock = MockAdb(trace=trace)
            with patch.dict(os.environ, {'RUNNER_ENVIRONMENT': 'github-hosted'}), contextlib.redirect_stdout(io.StringIO()) as out:
                p.run(mock)
            self.assertEqual(mock.instruments(), 1)
            self.assertEqual(mock.methods(), ['createHiddenOwnerRepairFixtures'] + ['verifyHiddenOwnerRepairFixture']*4 + ['cleanup']*2)
            self.assertEqual(out.getvalue().count('D24_HIDDEN_OWNER_RESULT'), 1)
            self.assertIn('owner_verified_before_after=true cleanup=true external_samsung=NOT_RUN', out.getvalue())

    def test_write_result_and_independent_owner_gate(self):
        lines = [
            'FOREIGN_HIDDEN_WRITE_PREFLIGHT package_visible=false provider_visible=false owner_visible=false production_preview=false',
            'FOREIGN_ANDROID_CONSENT approve=false result=0',
            'FOREIGN_HIDDEN_WRITE_DENIAL unchanged=true no_journal=true',
            'FOREIGN_ANDROID_CONSENT approve=true result=-1',
            'FOREIGN_HIDDEN_WRITE_GRANT selected_only=true owner_visible=false',
            'FOREIGN_HIDDEN_WRITE_RETURN stage=REINDEX_RETURNED exact=true owner_host_check=pending',
            'FOREIGN_HIDDEN_WRITE_PROBE actual_write=true real_consent=true bytes_dates_peers_preserved=true production_owner_gate_unchanged=true external_samsung=NOT_RUN',
        ]

        def trace(items):
            return '\n'.join('I/SPC_D24_FOREIGN( 123): ' + line for line in items)

        for visible in ('true', 'false'):
            actual = lines.copy()
            actual[4] = actual[4].replace('owner_visible=false', 'owner_visible=' + visible)
            self.assertIn('owner_visible_granted=' + visible, p.result(report(), trace(actual), exercise_write=True))
        for index in range(len(lines)):
            for bad in (lines[:index] + lines[index+1:],
                        lines[:index] + [lines[index]] + lines[index:],
                        lines[:index] + [lines[index] + ' invalid=true'] + lines[index+1:]):
                with self.subTest(bad=bad), self.assertRaises(RuntimeError):
                    p.result(report(), trace(bad), exercise_write=True)
        for failure in (None, 'post-owner', 'cleanup'):
            mock = MockAdb(fail=failure, trace=trace(lines), exercise_write=True)
            with patch.dict(os.environ, {'RUNNER_ENVIRONMENT': 'github-hosted'}), contextlib.redirect_stdout(io.StringIO()) as out:
                if failure is None:
                    p.run(mock, exercise_write=True)
                    self.assertIn('D24_HIDDEN_OWNER_WRITE_RESULT', out.getvalue())
                    self.assertIn('owner_verified_before_after=true cleanup=true', out.getvalue())
                else:
                    with self.assertRaises(RuntimeError):
                        p.run(mock, exercise_write=True)
                    self.assertNotIn('D24_HIDDEN_OWNER_WRITE_RESULT', out.getvalue())
                    if failure == 'post-owner':
                        self.assertNotIn('cleanup', mock.methods())
            self.assertEqual(mock.instruments(), 1)

    def test_owner_permission_exact_trace(self):
        for mode in ('date', 'burst'):
            preflight = (f'FOREIGN_OWNER_PERMISSION_PREFLIGHT mode={mode} protection=normal '
                         'package_visible=false provider_visible=false owner_visible=true no_write_grants=true')
            denied = 'FOREIGN_ANDROID_CONSENT approve=false result=0'
            approved = 'FOREIGN_ANDROID_CONSENT approve=true result=-1'
            final = (f'FOREIGN_OWNER_PERMISSION_RESULT mode={mode} verified=true real_consent=true '
                     'selected_only=true owner_observed=true durable=true external_samsung=NOT_RUN')
            lines = ([preflight, 'FOREIGN_JOURNALED_REINDEX_PREFLIGHT disabled_stale_invalid_refused=true',
                      denied, 'FOREIGN_JOURNALED_REINDEX_DENIAL unchanged=true no_journal=true replay_refused=true',
                      approved, 'FOREIGN_JOURNALED_REINDEX_RESULT result=VERIFIED exact=true unresolved=false',
                      'FOREIGN_JOURNALED_REINDEX_JOURNAL terminal=VERIFIED exact_plan=true replay_refused=true',
                      'FOREIGN_JOURNALED_REINDEX_REOPEN durable_terminal=true replay_refused=true', final]
                     if mode == 'date' else [preflight, denied, approved, final])

            def trace(items):
                return '\n'.join('I/SPC_D24_FOREIGN( 123): ' + line for line in items)

            self.assertIn(f'D24_OWNER_PERMISSION_RESULT mode={mode}', p.result(report(), trace(lines), owner_mode=mode))
            for index in range(len(lines)):
                for bad in (lines[:index] + lines[index+1:],
                            lines[:index] + [lines[index]] + lines[index:],
                            lines[:index] + [lines[index] + ' invalid=true'] + lines[index+1:]):
                    with self.subTest(mode=mode, bad=bad), self.assertRaises(RuntimeError):
                        p.result(report(), trace(bad), owner_mode=mode)
            with self.assertRaises(RuntimeError):
                p.result(report(), trace(lines[::-1]), owner_mode=mode)
        for renamed, name in ((False, '20200701_223000_001.jpg'), (True, '20200701_223000_001_saved.jpg')):
            p.owner_evidence(bundle(owner=p.OWNER, uri=SELECTED, folder=FOLDER, name=name),
                             DATA, 'selected', burst=True, renamed=renamed)
            with self.assertRaises(RuntimeError):
                p.owner_evidence(bundle(owner=p.OWNER, uri=SELECTED, folder=FOLDER, name=name),
                                 DATA, 'selected', burst=True, renamed=not renamed)
        p.owner_evidence(bundle(owner=p.OWNER, uri=PEER, folder=FOLDER, name='20200701_223000_002.jpg'),
                         DATA, 'peer', burst=True, renamed=True)

    def test_run_fail_closed(self):
        for failure, count in (('sdk', 0), ('dirty', 0), ('same-uid', 0), ('normal', 0), ('seed', 0),
                               ('pre-owner', 0), ('instrument-exit', 1), ('instrument-report', 1), ('post-owner', 1), ('cleanup', 1)):
            with self.subTest(failure=failure):
                mock = MockAdb(fail=failure)
                with patch.dict(os.environ, {'RUNNER_ENVIRONMENT': 'github-hosted'}), contextlib.redirect_stdout(io.StringIO()) as out, self.assertRaises(RuntimeError):
                    p.run(mock)
                self.assertEqual(mock.instruments(), count)
                self.assertNotIn('D24_HIDDEN_OWNER_RESULT', out.getvalue())
                if failure != 'cleanup':
                    self.assertNotIn('cleanup', mock.methods())
        mock = MockAdb()
        with patch.dict(os.environ, {'RUNNER_ENVIRONMENT': 'other'}), self.assertRaises(RuntimeError):
            p.run(mock)
        self.assertFalse(mock.calls)


if __name__ == '__main__':
    unittest.main(verbosity=2)
