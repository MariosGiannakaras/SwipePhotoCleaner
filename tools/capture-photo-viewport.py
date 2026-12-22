#!/usr/bin/env python3
"""Read-only production UI comparison on a dedicated, disposable CI emulator."""
import argparse
import base64
import hashlib
import importlib.util
from io import BytesIO
import itertools
import json
import os
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET

from PIL import Image

SPEC = importlib.util.spec_from_file_location('viewport', Path(__file__).with_name('verify-photo-viewport.py'))
v = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(v)
APP = v.APP
FIXTURE = APP + '.m06fixture'
BASE_SHA = '4795875a3b3c781e40fdb6026fbce3120572c7c6daaf847d67b37628f59a76d0'
SHAPES = ('portrait', 'landscape', 'square')
CONFIGS = ((420, '1.0'), (480, '1.3'))
PROFILES = {'standard': CONFIGS[0], 'large-text': CONFIGS[1]}
DESTINATIONS = ('ViewportLeftDestinationWithAnIntentionallyLongName',
                'ViewportRightDestinationWithAnIntentionallyLongName')


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def adb(*args, timeout=30):
    return subprocess.run(['adb', *args], check=True, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, timeout=timeout).stdout


def shell(*args):
    return adb('shell', *args).decode().strip()


def bundle(raw):
    require(raw.startswith('Result: Bundle[{') and raw.endswith('}]'), 'Invalid fixture response: ' + raw)
    result = {}
    for item in raw[len('Result: Bundle[{'):-2].split(', '):
        key, sep, value = item.partition('=')
        require(sep and key not in result, 'Malformed fixture response')
        result[key] = value
    return result


def fixture(method, arg):
    return bundle(shell('content', 'call', '--uri', 'content://' + FIXTURE, '--method', method, '--arg', arg))


def verify_viewport(uri):
    # The fixture provider's verifyViewport branch is read-only and hashes
    # the exact synthetic original. #298's adb content client exited 139.
    # A failed client has supplied NO observation: consume a bounded fresh
    # read-only observation, never repeat create/cleanup/input or accept
    # invalid/different returned data. Same policy as hierarchy observation.
    for attempt in range(3):
        try:
            return fixture('verifyViewport', uri)
        except subprocess.CalledProcessError as error:
            if error.returncode not in (134, 139):
                raise
            print(f'D23_VIEWPORT_FIXTURE_PROCESS_EXIT attempt={attempt+1}/3 code={error.returncode}', flush=True)
            if attempt == 2:
                raise RuntimeError('No valid fresh viewport fixture observation after three attempts') from error
            time.sleep(.25)


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def hierarchy():
    path = '/data/local/tmp/spc-d23-window.xml'
    # A new Activity/window can briefly produce empty or malformed XML even
    # when uiautomator returns success. Poll only fresh read-only observations;
    # never replay a launch, tap, swipe or media operation on this boundary.
    for attempt in range(3):
        shell('rm', '-f', path)
        try:
            shell('uiautomator', 'dump', path)
        except subprocess.CalledProcessError as error:
            if error.returncode not in (134, 139):
                raise
            # #257 and #270: read-only UIAutomator exited 139 and 134.
            # Discard partial/stale dumps; use the existing observation budget,
            # never replay input or a media operation. The cause is unproven.
            print(f'D23_VIEWPORT_HIERARCHY_PROCESS_EXIT attempt={attempt+1}/3 code={error.returncode}', flush=True)
            if attempt == 2:
                raise RuntimeError('No valid fresh viewport hierarchy after three observations') from error
            time.sleep(.25)
            continue
        raw = adb('exec-out', 'cat', path)
        try:
            root = ET.fromstring(raw)
            if root.tag != 'hierarchy':
                raise ET.ParseError('unexpected hierarchy root')
            return raw, root
        except ET.ParseError as error:
            print(f'D23_VIEWPORT_HIERARCHY_INVALID attempt={attempt+1}/3 bytes={len(raw)} reason={error}', flush=True)
            if attempt == 2:
                raise RuntimeError('No valid fresh viewport hierarchy after three observations') from error
            time.sleep(.25)


def bounds(node):
    match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
    require(match is not None, 'Invalid native bounds')
    box = tuple(map(int, match.groups()))
    require(min(v.size(box)) > 0, 'Empty native bounds')
    return box


def tagged(root, tag, label=None, clickable=True):
    nodes = [n for n in root.iter('node') if n.get('package') == APP and n.get('resource-id') == tag]
    if len(nodes) != 1:
        return None
    node = nodes[0]
    if node.get('enabled') != 'true' or (clickable and node.get('clickable') != 'true'):
        return None
    if label is not None and not any(label in (n.get('text'), n.get('content-desc')) for n in node.iter('node')):
        return None
    return node


def text_action(root, label):
    # The menu label can be a child of the clickable Compose row.
    candidates = [n for n in root.iter('node') if n.get('package') == APP
                  and n.get('clickable') == 'true' and n.get('enabled') == 'true'
                  and any(label in (c.get('text'), c.get('content-desc')) for c in n.iter('node'))]
    leaves = [n for n in candidates if not any(other is not n and other in list(n.iter('node')) for other in candidates)]
    return leaves[0] if len(leaves) == 1 else None


def wait_for(predicate, description, seconds=35):
    # Poll observation, never replay a tap or select an unexpected row.
    deadline = time.monotonic() + seconds
    last = None
    while time.monotonic() < deadline:
        raw, root = hierarchy()
        last = root
        found = predicate(root)
        if found is not None and found is not False:
            return found
        time.sleep(.25)
    labels = [(n.get('resource-id'), n.get('text')) for n in last.iter('node') if n.get('package') == APP] if last is not None else []
    raise RuntimeError(f'{description} not observed; {labels[:50]}')


def tap(node):
    l, t, r, b = bounds(node)
    shell('input', 'tap', str((l+r)//2), str((t+b)//2))


def tap_tag(tag, label=None):
    tap(wait_for(lambda root: tagged(root, tag, label), tag))


def find_home_action(predicate, description):
    # Home is scrollable and its remembered position can differ between routes.
    # Reuse the fresh hierarchy that already established Home readiness.
    # After an input, always obtain a new hierarchy before deciding again.
    root = wait_for(lambda root: root if tagged(root, 'homeList', clickable=False) is not None else None,
                    'Home list')
    for index, direction in enumerate(('top', 'top', 'top', 'bottom', 'bottom', 'bottom')):
        if index:
            _, root = hierarchy()
        found = predicate(root)
        if found is not None:
            return found
        container = tagged(root, 'homeList', clickable=False)
        require(container is not None, 'Home list disappeared')
        l, t, r, b = bounds(container)
        near_top, near_bottom = t+(b-t)//4, t+(b-t)*3//4
        start, end = (near_top, near_bottom) if direction == 'top' else (near_bottom, near_top)
        shell('input', 'swipe', str((l+r)//2), str(start), str((l+r)//2), str(end), '350')
    return wait_for(predicate, description)


def back():
    shell('input', 'keyevent', '4')


def enter_text(tag, value):
    require(re.fullmatch(r'[A-Za-z0-9_/]+', value), 'Unsafe test text')
    tap_tag(tag)
    shell('input', 'text', value)
    # A fresh field, not a replace on an unknown existing value.
    wait_for(lambda root: tagged(root, tag, value, clickable=False), tag + ' text')
    back()


def prepare_pair():
    tap(find_home_action(lambda root: tagged(root, 'homeNewPair', 'New setup'), 'New setup'))
    for side, name in zip(('Left', 'Right'), DESTINATIONS):
        tag = 'pairEditor' + side + 'Path'
        # The second path can be below the form at default font. Scroll only
        # after observing its absence, without retrying a previous input.
        _, root = hierarchy()
        if tagged(root, tag) is None:
            form = wait_for(lambda x: tagged(x, 'pairEditorForm', clickable=False), 'pair editor form')
            l, t, r, b = bounds(form)
            shell('input', 'swipe', str((l+r)//2), str(b-30), str((l+r)//2), str(t+30), '350')
        enter_text(tag, 'Pictures/' + name + '/')
    tap_tag('pairEditorSave', 'Save pair')
    return find_home_action(pair_tag, 'one saved pair')


def pair_tag(root):
    tags = {n.get('resource-id') for n in root.iter('node') if n.get('package') == APP
            and re.fullmatch(r'pairSort:\d+', n.get('resource-id', ''))}
    return next(iter(tags)) if len(tags) == 1 else None


def select_type(media_type):
    current = wait_for(lambda root: tagged(root, 'sortMediaTypeFilter'), 'media filter')
    if any(n.get('text') == media_type for n in current.iter('node')):
        return  # Already verified on a fresh enabled node; no input to settle.
    tap(current)
    tap(wait_for(lambda root: text_action(root, media_type), 'media type ' + media_type))
    wait_for(lambda root: tagged(root, 'sortMediaTypeFilter', media_type), 'applied media type')


def folder_key(path):
    volume = 'external_primary'
    return base64.urlsafe_b64encode(f'{len(volume)}:{volume}{path}'.encode()).decode().rstrip('=')


def select_scope(path):
    tap_tag('sortSourceAlbums')
    # Both the released and candidate builds have complementary selection.
    tap_tag('sourceAlbumNone')
    enter_text('sourceAlbumSearch', path.rstrip('/').split('/')[-1])
    tap_tag('sourceAlbum:' + folder_key(path))
    tap_tag('applySourceAlbums', 'Apply')
    wait_for(lambda root: tagged(root, 'sortSourceAlbums', path.rstrip('/').split('/')[-1]), 'applied exact source')


def package_version():
    dump = shell('dumpsys', 'package', APP)
    codes = set(re.findall(r'\bversionCode=(\d+)\b', dump))
    names = set(re.findall(r'\bversionName=([^\s]+)', dump))
    require(len(codes) == len(names) == 1, 'Ambiguous package identity')
    return int(codes.pop()), names.pop()


def insets(raw):
    found = set()
    for line in raw.splitlines():
        kind = re.search(r'\b(?:mType|type)=(statusBars|navigationBars)\b', line)
        frame = re.search(r'\b(?:mFrame|frame)=(\[\d+,\d+\]\[\d+,\d+\])', line)
        visible = re.search(r'\b(?:mVisible|visible)=true\b', line)
        if kind and frame and visible:
            found.add((kind[1], frame[1]))
    require(len(found) == 2 and {f[0] for f in found} == {'statusBars', 'navigationBars'}, 'Ambiguous or missing visible system insets')
    return sorted(found)


def inset_diagnostics(raw):
    """Bound the actual guest window/inset witnesses; do not normalize frames."""
    return [line.strip()[:500] for line in raw.splitlines()
            if re.search(r'\b(?:mType|type)=(?:statusBars|navigationBars|displayCutout)\b|'
                         r'\b(?:DisplayFrames|mDisplayRotation|mCurrentFocus|mFocusedApp)\b', line)][:40]


def environment(density, font, night):
    screen = shell('wm', 'size')
    require(screen == 'Physical size: 1080x2400', 'Unexpected physical display: ' + screen)
    density_raw = shell('wm', 'density')
    current = int(re.findall(r'(?:Physical|Override) density: (\d+)', density_raw)[-1])
    require(current == density, 'Density override not observed')
    require(float(shell('settings', 'get', 'system', 'font_scale')) == float(font), 'Font scale mismatch')
    config = shell('am', 'get-config')
    require(re.search(r'-(?:night|notnight)-', config) is not None, 'Missing real configuration night mode')
    require(('-night-' in config) == night, 'Night mode mismatch')
    pkg = shell('dumpsys', 'package', APP)
    for permission in ('READ_MEDIA_IMAGES', 'READ_MEDIA_VIDEO', 'ACCESS_MEDIA_LOCATION'):
        require(re.search(r'android\.permission\.' + permission + r': granted=true\b', pkg), 'Full access not verified: ' + permission)
    return dict(density=current, font_scale=float(font), night=night, access='full-original',
                insets=insets(shell('dumpsys', 'window', 'displays')))


def configure(density, font, night):
    shell('am', 'force-stop', APP)
    shell('wm', 'density', str(density))
    shell('settings', 'put', 'system', 'font_scale', font)
    shell('cmd', 'uimode', 'night', 'yes' if night else 'no')
    launch()


def launch():
    require('Status: ok' in shell('am', 'start', '-W', '-n', APP + '/.MainActivity'), 'Production launch failed')
    wait_for(lambda root: tagged(root, 'homeList', clickable=False), 'loaded Home')


def cases(profile=None):
    configs = CONFIGS if profile is None else (PROFILES[profile],)
    for (density, font), night, mode, media, shape in itertools.product(
            configs, (False, True), ('keep-trash', 'pair'), ('Photos', 'All'), SHAPES):
        yield density, font, night, mode, media, shape


def observed_context(root, meta, expected_count):
    """Bind the capture to the exact visible source, mode and count."""
    count_prefix = f'{expected_count} remaining · '
    counts = [n for n in root.iter('node') if n.get('package') == APP
              and re.match(r'^\d+ remaining · ', n.get('text', ''))]
    scope = tagged(root, 'sortSourceAlbums', meta['scope'].rstrip('/').split('/')[-1])
    media = tagged(root, 'sortMediaTypeFilter', meta['media_type'])
    directions = [tagged(root, 'sort' + side + 'Destination', name, clickable=False)
                  for side, name in zip(('Left', 'Right'), meta['destinations'])]
    if len(counts) != 1 or not counts[0].get('text', '').startswith(count_prefix) or scope is None or media is None or not all(n is not None for n in directions):
        return None
    return (counts[0].get('text'), bounds(counts[0]), bounds(scope), bounds(media),
            *(bounds(n) for n in directions))


def observe(meta, video_uri, expected_count):
    deadline = time.monotonic() + 40
    previous = None
    browsed = False
    last_error = None
    tag = 'sortPhoto:' + meta['uri']
    while time.monotonic() < deadline:
        xml, root = hierarchy()
        # The mixed scope really contains a second, foreign-owned video.
        context = observed_context(root, meta, expected_count)
        node = tagged(root, tag, clickable=False)
        if node is None and video_uri and not browsed and context is not None:
            video = tagged(root, 'sortPhoto:' + video_uri, clickable=False)
            if video is not None:
                l, t, r, b = bounds(video)
                shell('input', 'swipe', str((l+r)//2), str(t+(b-t)*3//4), str((l+r)//2), str(t+(b-t)//4), '350')
                browsed = True
        if node is not None and context is not None:
            raw = adb('exec-out', 'screencap', '-p')
            require(len(raw) <= 16_000_000, 'Oversize capture')
            try:
                with Image.open(BytesIO(raw)) as frame:
                    require(frame.size == (1080, 2400), 'Unexpected native screenshot size')
                    box = v.native_bounds(xml, meta['uri'])
                    measurement = v.measure(frame, box, (meta['width'], meta['height']), patterned=True)
                    background = (16, 17, 19) if meta['night'] else (243, 242, 246)
                    chrome = frame.convert('RGB').crop((0, 0, frame.width, box[1]))
                    require(v.color_mask(chrome, background, tolerance=2).histogram()[255] >= chrome.width * 4, 'Expected theme background not observed')
                _, after = hierarchy()
                after_node = tagged(after, tag, clickable=False)
                require(after_node is not None and bounds(after_node) == bounds(node), 'Viewport changed during capture')
                require(observed_context(after, meta, expected_count) == context, 'Scope, filter, count or destinations changed during capture')
                signature = (context, bounds(node), measurement['stage'], measurement['image'])
                if previous == signature:
                    return xml, raw
                previous = signature
            except (ValueError, RuntimeError) as error:
                last_error = error
                previous = None
        else:
            previous = None
        time.sleep(.25)
    raise RuntimeError('No stable exact fixture viewport: ' + str(last_error))


def prepare_capture_profile(profile, version):
    # Keep the existing standard-size fixture setup; the large-text pair
    # editor has a different fold. Then establish the same explicit guest
    # night→light transition for both APKs before recording either matrix.
    # #268: baseline initial light status bar 74px, subsequent dark and
    # candidate light 136px. Verify the actual settings, never normalize
    # the insets or retry a mismatched capture.
    configure(420, '1.0', False)
    pair = prepare_pair()
    density, font = PROFILES[profile]
    for night in (True, False):
        configure(density, font, night)
        observed = environment(density, font, night)
        print('D23_VIEWPORT_INITIAL_INSET_WITNESS version=' + str(version) +
              ' night=' + str(night) + ' ' + json.dumps(dict(
                  insets=observed['insets'],
                  witness=inset_diagnostics(shell('dumpsys', 'window', 'displays')))), flush=True)
    return pair, (density, font, False)


def record_version(apk, version, fixtures, output, profile, baseline_records=None):
    from compact_visual_evidence import emit_compact
    require('Success' in adb('install', str(apk), timeout=120).decode(), 'Install failed')
    require(package_version() == (version, '0.1.' + str(version-1)), 'Wrong installed release')
    for permission in ('READ_MEDIA_IMAGES', 'READ_MEDIA_VIDEO', 'ACCESS_MEDIA_LOCATION', 'POST_NOTIFICATIONS'):
        shell('pm', 'grant', APP, 'android.permission.' + permission)
    pair, last_config = prepare_capture_profile(profile, version)
    records = {}
    for density, font, night, mode, media, shape in cases(profile):
        config = density, font, night
        if config != last_config:
            configure(*config)
            last_config = config
        route = 'homeKeepTrash' if mode == 'keep-trash' else pair
        tap(find_home_action(lambda root: tagged(root, route), route))
        select_type(media)
        photo, video = fixtures[shape]
        select_scope(photo['path'])
        # Both package builds use the same persistent fixture UID and bytes.
        require(verify_viewport(photo['uri']) == photo, 'Photo fixture changed before capture')
        require(verify_viewport(video['uri']) == video, 'Video fixture changed before capture')
        meta = dict(uri=photo['uri'], width=int(photo['width']), height=int(photo['height']),
                    version=version, mode=mode, media_type=media, scope=photo['path'],
                    fixture_sha256=photo['sha256'], pattern=photo['pattern'],
                    scope_video_uri=video['uri'] if media == 'All' else None,
                    scope_video_sha256=video['sha256'] if media == 'All' else None,
                    destinations=list(DESTINATIONS if mode == 'pair' else ('Trash', 'Keep')))
        meta.update(environment(*config))
        xml, raw = observe(meta, video['uri'] if media == 'All' else None, 2 if media == 'All' else 1)
        require(environment(*config) == {key: meta[key] for key in ('density', 'font_scale', 'night', 'access', 'insets')}, 'Configuration changed during capture')
        # Re-read identity/settings after the actual stable pixels, before recording.
        require(package_version() == (version, '0.1.' + str(version-1)), 'Package changed during capture')
        require(verify_viewport(photo['uri']) == photo, 'Photo changed during capture')
        require(verify_viewport(video['uri']) == video, 'Video changed during capture')
        name = f'{density}-{font}-{int(night)}-{mode}-{media}-{shape}'
        case = output / str(version) / name
        case.mkdir(parents=True, exist_ok=False)
        (case / 'window.xml').write_bytes(xml)
        (case / 'screen.png').write_bytes(raw)
        (case / 'capture.json').write_text(json.dumps(meta, sort_keys=True))
        # Parse and measure each saved final PNG once. Baseline records are
        # only reused within this same isolated emulator invocation.
        record = v.capture_record(case)
        records[name] = record
        print('D23_VIEWPORT_CAPTURE ' + name + ' ' + json.dumps(record, sort_keys=True), flush=True)
        emit_compact('D23_VIEWPORT_' + str(version) + '_' + name.upper().replace('.', '_').replace('-', '_'), raw, focused=True)
        if version == 27:
            baseline = baseline_records[name]
            if baseline['insets'] != record['insets']:
                # Preserve the exact mismatch and original capture, and obtain
                # bounded real guest evidence for the next diagnosis. No
                # change to system state, capture retry or comparator waiver.
                try:
                    witness = inset_diagnostics(shell('dumpsys', 'window', 'displays'))
                    print('D23_VIEWPORT_INSET_WITNESS ' + json.dumps(witness), flush=True)
                except (subprocess.SubprocessError, OSError) as error:
                    print('D23_VIEWPORT_INSET_WITNESS_UNAVAILABLE ' + type(error).__name__, flush=True)
            result = v.compare(baseline, record)
            print('D23_VIEWPORT_MATCH ' + name + ' ' + json.dumps(result, sort_keys=True), flush=True)
        back()
        wait_for(lambda root: tagged(root, 'homeList', clickable=False), 'return Home')
    require('Success' in adb('uninstall', APP, timeout=60).decode(), 'Disposable app uninstall failed')
    return records


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('candidate', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--profile', required=True, choices=tuple(PROFILES))
    args = parser.parse_args()
    require(os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted'
            and os.environ.get('SPC_EMULATOR_LANE') == 'viewport', 'Not the disposable viewport CI lane')
    require(re.fullmatch(r'emulator-\d+', adb('get-serialno').decode().strip()), 'Not an emulator serial')
    require(shell('getprop', 'ro.kernel.qemu') == '1', 'Not Android emulator')
    require(digest(args.baseline) == BASE_SHA, 'Released baseline checksum mismatch')
    require(not shell('pm', 'list', 'packages', APP).splitlines().count('package:' + APP), 'App already installed')
    require(not shell('pm', 'list', 'packages', APP).splitlines().count('package:' + APP + '.test'), 'Instrumentation already installed')
    args.output.mkdir(parents=True, exist_ok=False)
    fixtures = {}
    created = []
    for shape in SHAPES:
        video = fixture('createViewportVideo', shape)
        created.append(video['uri'])
        photo = fixture('createViewport', shape)
        created.append(photo['uri'])
        fixtures[shape] = (verify_viewport(photo['uri']), verify_viewport(video['uri']))
        require(fixtures[shape][0]['sha256'] == photo['sha256'] and fixtures[shape][1]['sha256'] == video['sha256'], 'Fixture creation/readback mismatch')
    try:
        baseline = record_version(args.baseline, 26, fixtures, args.output, args.profile)
        candidate = record_version(args.candidate, 27, fixtures, args.output, args.profile, baseline)
        expected = {f'{d}-{f}-{int(n)}-{m}-{t}-{s}' for d, f, n, m, t, s in cases(args.profile)}
        require(len(expected) == 24 and set(baseline) == set(candidate) == expected, 'Unexpected shard matrix')
        for version in ('26', '27'):
            require({p.name for p in (args.output / version).iterdir()} == expected, 'Incomplete capture matrix')
        for uri in created:
            require(fixture('cleanup', uri) == {'deleted': '1'}, 'Fixture cleanup failed')
    finally:
        # Dedicated emulator only. Never clear or replace real device data.
        shell('wm', 'density', 'reset')
        shell('settings', 'put', 'system', 'font_scale', '1.0')
        shell('cmd', 'uimode', 'night', 'no')
    print(f'D23_VIEWPORT_MATRIX_PASS profile={args.profile} 24 matched cases; 48 native captures', flush=True)


if __name__ == '__main__':
    main()
