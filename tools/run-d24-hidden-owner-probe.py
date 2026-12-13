#!/usr/bin/env python3
"""Independently verify synthetic owner before/after a read-only or exact-consent write probe."""
import os
import re
import subprocess
import sys

APP = 'com.marios.swipephotocleaner'
OWNER = APP + '.d24hiddenowner'
NORMAL = APP + '.m06fixture'
CLASS = APP + '.data.MediaPerformanceDeviceTest'
METHOD = 'boundedProviderScanThumbnailAndVerifiedMoveCosts'
MODE = 'foreign-reindex-unqueried-owner'
URI = r'content://media/external_primary/images/media/[1-9][0-9]*'
FOLDER = r'Pictures/SPCD24Foreign_[0-9]+/'


def require(condition, reason):
    if not condition:
        raise RuntimeError(reason)


def adb(*args, timeout=60):
    return subprocess.run(['adb', *args], check=True, capture_output=True,
                          text=True, timeout=timeout).stdout.strip()


def bundle(raw, keys):
    require(raw.startswith('Result: Bundle[{') and raw.endswith('}]'), 'Invalid fixture bundle')
    result = {}
    for item in raw[len('Result: Bundle[{'):-2].split(', '):
        key, sep, value = item.partition('=')
        require(sep and key in keys and key not in result, 'Unexpected fixture field')
        result[key] = value
    require(set(result) == keys, 'Incomplete fixture fields')
    return result


def packages(raw):
    result = {}
    for line in raw.splitlines():
        match = re.fullmatch(r'package:([A-Za-z0-9_.]+) uid:([0-9]+)', line)
        require(match is not None, 'Invalid package/UID listing')
        name, uid = match.groups()
        require(name not in result, 'Duplicate package')
        result[name] = int(uid)
    return result


def seed(raw):
    data = bundle(raw, {'owner', 'selected', 'peer', 'folder'})
    require(data['owner'] == OWNER and re.fullmatch(FOLDER, data['folder']), 'Wrong fixture owner or folder')
    require(all(re.fullmatch(URI, data[k]) for k in ('selected', 'peer')) and
            data['selected'] != data['peer'], 'Invalid fixture URIs')
    return data


def owner_evidence(raw, data, kind):
    actual = bundle(raw, {'owner', 'uri', 'folder', 'name'})
    expected = dict(owner=OWNER, uri=data[kind], folder=data['folder'],
                    name='date_probe.jpg' if kind == 'selected' else 'reindex_peer.jpg')
    require(actual == expected, 'Fixture owner evidence mismatch')


def result(report, trace, exercise_write=False):
    lines = report.splitlines()
    for line, count in ((f'INSTRUMENTATION_STATUS: class={CLASS}', 2),
                        (f'INSTRUMENTATION_STATUS: test={METHOD}', 2),
                        ('INSTRUMENTATION_CODE: -1', 1), ('OK (1 test)', 1)):
        require(lines.count(line) == count, 'Wrong instrumentation identity/result: ' + line)
    require([line for line in lines if line.startswith('INSTRUMENTATION_STATUS_CODE:')] ==
            ['INSTRUMENTATION_STATUS_CODE: 1', 'INSTRUMENTATION_STATUS_CODE: 0'], 'Wrong instrumentation statuses')
    require(not any(line.startswith(('INSTRUMENTATION_FAILED:', 'INSTRUMENTATION_STATUS: stack=')) for line in lines),
            'Instrumentation failure evidence')
    observed = [m.group(1) for line in trace.splitlines()
                if (m := re.fullmatch(r'I/SPC_D24_FOREIGN\( *[0-9]+\): (FOREIGN_.*)', line))]
    if exercise_write:
        require(len(observed) == 7, 'Wrong hidden-owner write trace length')
        before = re.fullmatch(r'FOREIGN_HIDDEN_WRITE_PREFLIGHT package_visible=(true|false) '
                              r'provider_visible=(true|false) owner_visible=(true|false) production_preview=(true|false)',
                              observed[0])
        grant = re.fullmatch(r'FOREIGN_HIDDEN_WRITE_GRANT selected_only=true owner_visible=(true|false)', observed[4])
        require(before is not None and grant is not None, 'Invalid hidden-owner evidence')
        package, provider, owner, preview = before.groups()
        require(owner == preview, 'Production owner policy mismatch')
        require(observed[1:4] == ['FOREIGN_ANDROID_CONSENT approve=false result=0',
                                 'FOREIGN_HIDDEN_WRITE_DENIAL unchanged=true no_journal=true',
                                 'FOREIGN_ANDROID_CONSENT approve=true result=-1'], 'Invalid actual consent trace')
        require(observed[5:] == [
            'FOREIGN_HIDDEN_WRITE_RETURN stage=REINDEX_RETURNED exact=true owner_host_check=pending',
            'FOREIGN_HIDDEN_WRITE_PROBE actual_write=true real_consent=true bytes_dates_peers_preserved=true production_owner_gate_unchanged=true external_samsung=NOT_RUN'
        ], 'Invalid write return evidence')
        return (f'D24_HIDDEN_OWNER_WRITE_RESULT package_visible={package} provider_visible={provider} '
                f'owner_visible_before={owner} owner_visible_granted={grant.group(1)} actual_write=true '
                'production_owner_gate_unchanged=true')
    require(len(observed) == 1, 'Expected one owner observation')
    marker = re.fullmatch(r'FOREIGN_HIDDEN_OWNER_PROBE package_visible=(true|false) provider_visible=(true|false) '
                          r'owner_visible=(true|false) preview_eligible=(true|false) unchanged=true '
                          r'no_grants=true no_journal=true actual_write=NOT_RUN', observed[0])
    require(marker is not None, 'Invalid owner observation')
    package, provider, owner, preview = marker.groups()
    require(owner == preview, 'Owner policy mismatch')
    return f'D24_HIDDEN_OWNER_RESULT package_visible={package} provider_visible={provider} owner_visible={owner} preview_eligible={preview} actual_write=NOT_RUN'


def run(call=adb, exercise_write=False):
    require(os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted', 'Requires disposable hosted runner')
    require(call('shell', 'getprop', 'ro.build.version.sdk') == '37', 'Wrong Android SDK')
    initial = packages(call('shell', 'pm', 'list', 'packages', '-U'))
    require(not {APP, APP+'.test', OWNER, NORMAL}.intersection(initial), 'Not a clean fixture emulator')
    call('install', 'app/build/outputs/apk/debug/app-debug.apk')
    call('install', '-t', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk')
    call('install', 'm06fixture/build/outputs/apk/debug/m06fixture-debug.apk')
    installed = packages(call('shell', 'pm', 'list', 'packages', '-U'))
    require({APP, APP+'.test', OWNER}.issubset(installed) and NORMAL not in installed and
            installed[APP] != installed[OWNER], 'Fixture is not separate and unqueried')
    for permission in ('READ_MEDIA_IMAGES', 'ACCESS_MEDIA_LOCATION'):
        call('shell', 'pm', 'grant', APP, 'android.permission.' + permission)

    def fixture(method, arg):
        return call('shell', 'content', 'call', '--uri', 'content://' + OWNER, '--method', method, '--arg', arg)

    data = seed(fixture('createHiddenOwnerRepairFixtures', 'reindex'))
    for kind in ('selected', 'peer'):
        owner_evidence(fixture('verifyHiddenOwnerRepairFixture', data[kind]), data, kind)
    call('logcat', '-c')
    try:
        report = call('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', CLASS+'#'+METHOD,
                      '-e', 'spcRepairProbeOnly', MODE + ('-write' if exercise_write else ''), '-e', 'spcHiddenSelected', data['selected'],
                      '-e', 'spcHiddenPeer', data['peer'], '-e', 'spcHiddenFolder', data['folder'],
                      APP+'.test/androidx.test.runner.AndroidJUnitRunner', timeout=480)
        print(report, flush=True)
    finally:
        trace = call('logcat', '-d', '-v', 'brief', '-s', 'SPC_D24_FOREIGN:I', 'AndroidRuntime:E')
        print(trace, flush=True)
    outcome = result(report, trace, exercise_write=exercise_write)
    for kind in ('selected', 'peer'):
        owner_evidence(fixture('verifyHiddenOwnerRepairFixture', data[kind]), data, kind)
    for kind in ('selected', 'peer'):
        require(bundle(fixture('cleanup', data[kind]), {'deleted'}) == {'deleted': '1'}, 'Fixture cleanup failed')
    print(outcome + ' separate_uid=true owner_verified_before_after=true cleanup=true external_samsung=NOT_RUN', flush=True)


if __name__ == '__main__':
    scope = os.environ.get('SPC_D24_SCOPE', 'unqueried-owner')
    require(scope in ('unqueried-owner', 'unqueried-owner-write'), 'Unexpected hidden-owner scope')
    run(exercise_write=scope == 'unqueried-owner-write')
