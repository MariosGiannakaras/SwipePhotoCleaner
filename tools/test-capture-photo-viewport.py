#!/usr/bin/env python3
"""Host-only checks of the dedicated viewport driver; no adb or APK."""
import importlib.util
import json
import re
from pathlib import Path
import unittest
import subprocess
import xml.etree.ElementTree as ET
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location('driver', Path(__file__).with_name('capture-photo-viewport.py'))
d = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(d)


class DriverTest(unittest.TestCase):
    def test_exact_matrix(self):
        rows = list(d.cases())
        self.assertEqual(len(rows), 48)
        self.assertEqual(len(set(rows)), 48)
        for density, font in d.CONFIGS:
            self.assertEqual(sum(r[:2] == (density, font) for r in rows), 24)
        self.assertEqual(1080 * 160 // 480, 360)
        profiles = [set(d.cases(profile)) for profile in d.PROFILES]
        self.assertEqual([len(p) for p in profiles], [24, 24])
        self.assertFalse(profiles[0] & profiles[1])
        self.assertEqual(set.union(*profiles), set(rows))
        with self.assertRaises(KeyError):
            list(d.cases('unknown'))

    def test_workflow_owns_both_viewport_profiles_once(self):
        workflow = (Path(__file__).resolve().parents[1] / '.github/workflows/screenshots.yml').read_text()
        matrix = next(line for line in workflow.splitlines() if 'include:' in line and 'fromJSON(' in line)
        arrays = [json.loads(value) for value in re.findall(r"fromJSON\('([^']+)'\)", matrix)]
        self.assertEqual(len(arrays), 4)
        integrated, targeted, residual, source = arrays
        self.assertEqual(residual, [
            {'lane': 'audit-performance', 'viewport_profile': 'none'},
            {'lane': 'audit-accessibility', 'viewport_profile': 'none'},
        ])
        self.assertIn("github.ref == 'refs/heads/ci-audit-residual' && fromJSON(", matrix)
        self.assertIn("(github.ref == 'refs/heads/ci-audit-residual' && matrix.lane == 'connected')", workflow)
        self.assertEqual([row['viewport_profile'] for row in integrated if row['lane'] == 'viewport'],
                         list(d.PROFILES))
        self.assertEqual([row['lane'] for row in integrated if row['lane'] != 'viewport'],
                         ['connected', 'connected-extra', 'recovery', 'motion'])
        self.assertEqual([row['lane'] for row in targeted], ['connected-extra', 'motion'])
        self.assertEqual([row['lane'] for row in source], ['connected'])
        self.assertIn('SPC_VIEWPORT_PROFILE: ${{ matrix.viewport_profile }}', workflow)
        dispatcher = Path(__file__).with_name('run-m07-emulator-lane.sh').read_text()
        self.assertIn('--profile "${SPC_VIEWPORT_PROFILE:?', dispatcher)

    def test_both_versions_prepare_same_actual_profile_after_standard_pair_setup(self):
        for profile, (density, font) in d.PROFILES.items():
            for version in (26, 27):
                events = []
                def configure(*args):
                    events.append(('configure', args))
                def prepare():
                    events.append(('pair',))
                    return 'pairSort:1'
                def environment(*args):
                    events.append(('environment', args))
                    return {'insets': [('statusBars', '[0,0][1080,136]')]}
                with patch.object(d, 'configure', side_effect=configure), \
                     patch.object(d, 'prepare_pair', side_effect=prepare), \
                     patch.object(d, 'environment', side_effect=environment), \
                     patch.object(d, 'shell', return_value=''), patch('builtins.print') as output:
                    self.assertEqual(d.prepare_capture_profile(profile, version),
                                     ('pairSort:1', (density, font, False)))
                self.assertEqual(events, [
                    ('configure', (420, '1.0', False)), ('pair',),
                    ('configure', (density, font, True)),
                    ('environment', (density, font, True)),
                    ('configure', (density, font, False)),
                    ('environment', (density, font, False)),
                ])
                self.assertEqual(output.call_count, 2)
        with patch.object(d, 'configure'), patch.object(d, 'prepare_pair'), \
             patch.object(d, 'environment', side_effect=RuntimeError('mismatch')):
            with self.assertRaisesRegex(RuntimeError, 'mismatch'):
                d.prepare_capture_profile('standard', 26)

    def test_home_uses_readiness_hierarchy_then_refreshes_after_scroll(self):
        def node(tag):
            return f'<node package="{d.APP}" resource-id="{tag}" enabled="true" clickable="true" bounds="[0,0][100,80]"/>'
        ready = ET.fromstring('<hierarchy>'+node('homeList')+node('homeKeepTrash')+'</hierarchy>')
        hidden = ET.fromstring('<hierarchy>'+node('homeList')+'</hierarchy>')
        predicate = lambda root: d.tagged(root, 'homeKeepTrash')
        with patch.object(d, 'wait_for', side_effect=lambda check, desc: check(ready)) as wait, \
             patch.object(d, 'hierarchy') as hierarchy, patch.object(d, 'shell') as shell:
            self.assertIs(d.find_home_action(predicate, 'Keep / Trash'), ready[1])
            wait.assert_called_once()
            hierarchy.assert_not_called()
            shell.assert_not_called()
        with patch.object(d, 'wait_for', side_effect=lambda check, desc: check(hidden)), \
             patch.object(d, 'hierarchy', return_value=(b'', ready)) as hierarchy, patch.object(d, 'shell') as shell:
            self.assertIs(d.find_home_action(predicate, 'Keep / Trash'), ready[1])
            hierarchy.assert_called_once()
            shell.assert_called_once()

    def test_media_filter_does_not_repeat_unchanged_observation(self):
        node = ET.fromstring('<node text="Photos"/>')
        with patch.object(d, 'wait_for', return_value=node) as wait, patch.object(d, 'tap') as tap:
            d.select_type('Photos')
            wait.assert_called_once()
            tap.assert_not_called()
        option = ET.fromstring('<node text="All"/>')
        with patch.object(d, 'wait_for', side_effect=[node, option, option]) as wait, patch.object(d, 'tap') as tap:
            d.select_type('All')
            self.assertEqual(wait.call_count, 3)
            self.assertEqual([call.args for call in tap.call_args_list], [(node,), (option,)])

    def test_bundle_requires_unique_fields(self):
        self.assertEqual(d.bundle('Result: Bundle[{uri=content://media/1, size=1}]'),
                         {'uri': 'content://media/1', 'size': '1'})
        for value in ('Error', 'Result: Bundle[{uri=1, uri=2}]', 'Result: Bundle[{broken}]'):
            with self.assertRaises(RuntimeError):
                d.bundle(value)

    def test_fixture_verification_observes_only_after_known_client_exit(self):
        uri = "content://media/external_primary/video/media/23"
        expected = {"uri": uri, "sha256": "a" * 64}
        def crash(code):
            return subprocess.CalledProcessError(code, ["adb", "shell", "content", "call"])
        with patch.object(d, 'fixture', side_effect=[crash(139), crash(134), expected]) as fixture, \
             patch.object(d.time, 'sleep') as sleep:
            self.assertEqual(d.verify_viewport(uri), expected)
            self.assertEqual([call.args for call in fixture.call_args_list],
                             [('verifyViewport', uri)] * 3)
            self.assertEqual(sleep.call_count, 2)
        with patch.object(d, 'fixture', side_effect=[crash(139), crash(139), crash(134)]) as fixture, \
             patch.object(d.time, 'sleep'):
            with self.assertRaisesRegex(RuntimeError, 'No valid fresh viewport fixture observation'):
                d.verify_viewport(uri)
            self.assertEqual(fixture.call_count, 3)
        for error in (crash(1), RuntimeError('Invalid fixture response'),
                      subprocess.TimeoutExpired('adb', 30)):
            with self.subTest(error=error), patch.object(d, 'fixture', side_effect=error) as fixture, \
                 patch.object(d.time, 'sleep') as sleep:
                with self.assertRaises(type(error)):
                    d.verify_viewport(uri)
                fixture.assert_called_once_with('verifyViewport', uri)
                sleep.assert_not_called()
        # A returned mismatch remains a mismatch; no second read to seek a match.
        with patch.object(d, 'fixture', return_value={'uri': uri, 'sha256': 'changed'}) as fixture:
            self.assertNotEqual(d.verify_viewport(uri), expected)
            fixture.assert_called_once_with('verifyViewport', uri)

    def test_insets_require_unique_visible_bars(self):
        a = 'InsetsSource id=1 type=statusBars frame=[0,0][1080,63] visible=true'
        b = 'InsetsSource id=2 type=navigationBars frame=[0,2337][1080,2400] visible=true'
        self.assertEqual(d.insets(a+'\n'+b), [('navigationBars', '[0,2337][1080,2400]'), ('statusBars', '[0,0][1080,63]')])
        for value in (a, a+'\n'+b.replace('true','false'), a+'\n'+b+'\n'+b.replace('2337','2330')):
            with self.assertRaises(RuntimeError):
                d.insets(value)

    def test_inset_diagnostics_are_bounded_and_do_not_normalize(self):
        status = 'InsetsSource id=1 type=statusBars frame=[0,0][1080,136] visible=true'
        cutout = 'InsetsSource id=2 type=displayCutout frame=[0,0][1080,74] visible=true'
        rotation = 'DisplayFrames w=1080 h=2400 r=0'
        self.assertEqual(d.inset_diagnostics('unrelated\n'+status+'\n'+cutout+'\n'+rotation),
                         [status, cutout, rotation])
        self.assertEqual(len(d.inset_diagnostics('\n'.join([status]*50))), 40)
        self.assertEqual(len(d.inset_diagnostics(status+'x'*600)[0]), 500)

    def test_actions_require_exact_package_tag_and_label(self):
        row = f'<node package="{d.APP}" resource-id="row" clickable="true" enabled="true" bounds="[0,0][100,80]"><node text="Apply"/></node>'
        root = ET.fromstring('<hierarchy>'+row+'</hierarchy>')
        self.assertEqual(d.bounds(d.tagged(root, 'row', 'Apply')), (0,0,100,80))
        self.assertIsNone(d.tagged(root, 'row', 'Cancel'))
        self.assertIsNone(d.tagged(ET.fromstring('<hierarchy>'+row+row+'</hierarchy>'), 'row'))
        self.assertIsNone(d.text_action(ET.fromstring('<hierarchy>'+row+row+'</hierarchy>'), 'Apply'))
        self.assertIsNone(d.tagged(ET.fromstring('<hierarchy>'+row.replace(d.APP,'android')+'</hierarchy>'), 'row'))

    def test_capture_context_requires_all_exact_visible_controls(self):
        def node(tag, label, clickable=True):
            return (f'<node package="{d.APP}" resource-id="{tag}" text="{label}" '
                    f'clickable="{str(clickable).lower()}" enabled="true" bounds="[0,0][100,80]"/>')
        meta = dict(scope='Pictures/ViewportPortrait/', media_type='All',
                    destinations=['Trash', 'Keep'])
        rows = [node('count', '2 remaining · 4 KB', False),
                node('sortSourceAlbums', 'ViewportPortrait'),
                node('sortMediaTypeFilter', 'All'),
                node('sortLeftDestination', 'Trash', False),
                node('sortRightDestination', 'Keep', False)]
        def context(values):
            return d.observed_context(ET.fromstring('<hierarchy>'+''.join(values)+'</hierarchy>'), meta, 2)
        original = context(rows)
        self.assertIsNotNone(original)
        for i in range(len(rows)):
            self.assertIsNone(context(rows[:i]+rows[i+1:]))
        self.assertIsNone(context(rows+[rows[0]]))
        self.assertIsNone(context(rows+[node('otherCount', '1 remaining · 2 KB', False)]))
        self.assertNotEqual(original, context([rows[0].replace('[100,80]', '[90,80]')]+rows[1:]))
        for old, new in (('2 remaining', '1 remaining'), ('ViewportPortrait', 'ViewportSquare'),
                         ('text="All"', 'text="Photos"'), ('text="Keep"', 'text="Trash"')):
            self.assertIsNone(context([row.replace(old, new) for row in rows]))
        self.assertNotEqual(original, context([row.replace('4 KB', '5 KB') for row in rows]))
        self.assertNotEqual(original, context([row.replace('[100,80]', '[90,80]') for row in rows]))

    def test_hierarchy_polls_only_fresh_observations(self):
        valid = b'<hierarchy><node/></hierarchy>'
        with patch.object(d, 'shell') as shell_mock, patch.object(d, 'adb', side_effect=[b'', b'<broken>', valid]) as adb_mock, patch.object(d.time, 'sleep'):
            raw, root = d.hierarchy()
            self.assertEqual(raw, valid)
            self.assertEqual(root.tag, 'hierarchy')
            self.assertEqual(adb_mock.call_count, 3)
            self.assertEqual([call.args[:2] for call in shell_mock.call_args_list],
                             [('rm', '-f'), ('uiautomator', 'dump')] * 3)

    def test_hierarchy_invalid_observations_fail_closed(self):
        with patch.object(d, 'shell') as shell_mock, patch.object(d, 'adb', side_effect=[b'', b'<unrelated/>', b'<broken>']) as adb_mock, patch.object(d.time, 'sleep'):
            with self.assertRaisesRegex(RuntimeError, 'No valid fresh viewport hierarchy'):
                d.hierarchy()
            self.assertEqual(adb_mock.call_count, 3)
            self.assertEqual(shell_mock.call_count, 6)

    def test_hierarchy_sigsegv_consumes_only_fresh_observation(self):
        valid = b'<hierarchy><node/></hierarchy>'
        for code in (134, 139):
            with self.subTest(code=code):
                crash = subprocess.CalledProcessError(code, ['adb', 'shell', 'uiautomator', 'dump'])
                with patch.object(d, 'shell', side_effect=['', crash, '', '']) as shell_mock, \
                     patch.object(d, 'adb', return_value=valid) as adb_mock, patch.object(d.time, 'sleep'):
                    raw, root = d.hierarchy()
                    self.assertEqual(raw, valid)
                    self.assertEqual(root.tag, 'hierarchy')
                    adb_mock.assert_called_once_with('exec-out', 'cat', '/data/local/tmp/spc-d23-window.xml')
                    self.assertEqual([call.args[:2] for call in shell_mock.call_args_list],
                                     [('rm', '-f'), ('uiautomator', 'dump')] * 2)
                with patch.object(d, 'shell', side_effect=['', crash]*3) as shell_mock, \
                     patch.object(d, 'adb') as adb_mock, patch.object(d.time, 'sleep'):
                    with self.assertRaisesRegex(RuntimeError, 'No valid fresh viewport hierarchy'):
                        d.hierarchy()
                    self.assertEqual(shell_mock.call_count, 6)
                    adb_mock.assert_not_called()

    def test_hierarchy_mixed_signal_exits_share_observation_budget(self):
        exits = [subprocess.CalledProcessError(code, ['adb', 'shell', 'uiautomator', 'dump'])
                 for code in (134, 139)]
        valid = b'<hierarchy><node/></hierarchy>'
        for final_xml in (valid, b'<broken>'):
            with self.subTest(final_xml=final_xml):
                with patch.object(d, 'shell', side_effect=['', exits[0], '', exits[1], '', '']) as shell_mock, \
                     patch.object(d, 'adb', return_value=final_xml) as adb_mock, patch.object(d.time, 'sleep') as sleep:
                    if final_xml == valid:
                        self.assertEqual(d.hierarchy()[0], valid)
                    else:
                        with self.assertRaisesRegex(RuntimeError, 'No valid fresh viewport hierarchy'):
                            d.hierarchy()
                    self.assertEqual([call.args[:2] for call in shell_mock.call_args_list],
                                     [('rm', '-f'), ('uiautomator', 'dump')] * 3)
                    adb_mock.assert_called_once_with('exec-out', 'cat', '/data/local/tmp/spc-d23-window.xml')
                    self.assertEqual(sleep.call_count, 2)

    def test_hierarchy_other_process_errors_are_not_reobserved(self):
        for code in (1, 137):
            with self.subTest(code=code):
                failure = subprocess.CalledProcessError(code, ['adb', 'shell', 'uiautomator', 'dump'])
                with patch.object(d, 'shell', side_effect=['', failure]) as shell_mock, \
                     patch.object(d, 'adb') as adb_mock, patch.object(d.time, 'sleep') as sleep:
                    with self.assertRaises(subprocess.CalledProcessError):
                        d.hierarchy()
                    self.assertEqual(shell_mock.call_count, 2)
                    adb_mock.assert_not_called()
                    sleep.assert_not_called()
        failure = subprocess.CalledProcessError(134, ['adb', 'shell', 'rm', '-f'])
        with patch.object(d, 'shell', side_effect=failure) as shell_mock, \
             patch.object(d, 'adb') as adb_mock, patch.object(d.time, 'sleep') as sleep:
            with self.assertRaises(subprocess.CalledProcessError):
                d.hierarchy()
            shell_mock.assert_called_once_with('rm', '-f', '/data/local/tmp/spc-d23-window.xml')
            adb_mock.assert_not_called()
            sleep.assert_not_called()

    def test_scope_uses_explicit_empty_selection_on_both_builds(self):
        path = 'Pictures/ViewportPortrait/'
        with patch.object(d, 'tap_tag') as taps, patch.object(d, 'enter_text') as search, patch.object(d, 'wait_for') as wait:
            d.select_scope(path)
            self.assertEqual([call.args for call in taps.call_args_list],
                             [('sortSourceAlbums',), ('sourceAlbumNone',),
                              ('sourceAlbum:' + d.folder_key(path),), ('applySourceAlbums', 'Apply')])
            search.assert_called_once_with('sourceAlbumSearch', 'ViewportPortrait')
            wait.assert_called_once()

    def test_package_identity_fails_on_ambiguity(self):
        with patch.object(d, 'shell', return_value='versionCode=21 minSdk=30\nversionName=0.1.20'):
            self.assertEqual(d.package_version(), (21, '0.1.20'))
        with patch.object(d, 'shell', return_value='versionCode=21\nversionCode=22\nversionName=0.1.20'):
            with self.assertRaises(RuntimeError):
                d.package_version()


if __name__ == '__main__':
    unittest.main(verbosity=2)
