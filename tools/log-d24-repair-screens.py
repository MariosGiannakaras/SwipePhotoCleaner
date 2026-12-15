#!/usr/bin/env python3
"""Export only the expected synthetic repair UI frames, after native success."""
import argparse
import subprocess
from hashlib import sha256

from compact_visual_evidence import MAX_COMPACT_SOURCE_BYTES, emit_compact

DIRECTORY = '/data/local/tmp/SwipePhotoCleanerD24'
FRAMES = {
    'date-batch': ('date-recovery-blocked', 'date-selected', 'date-review',
                   'date-consent', 'date-denied', 'date-running', 'date-stop-requested', 'date-verified', 'date-rescanned'),
    'burst-batch': ('burst-selected', 'burst-review', 'burst-recovery-blocked',
                    'burst-consent', 'burst-denied', 'burst-running', 'burst-stop-requested', 'burst-verified', 'burst-rescanned'),
}


def adb(*args):
    return subprocess.run(['adb', *args], capture_output=True, check=True, timeout=15).stdout


def export(scope):
    labels = FRAMES[scope]
    actual = adb('shell', 'ls', '-1', DIRECTORY).decode('ascii').splitlines()
    expected = {f'{label}.png' for label in labels}
    if len(actual) != len(expected) or set(actual) != expected:
        raise ValueError(f'Unexpected D24 screen inventory for {scope}: {actual!r}')
    frames = []
    hashes = set()
    for label in labels:
        raw = adb('exec-out', 'cat', f'{DIRECTORY}/{label}.png')
        if not raw.startswith(b'\x89PNG\r\n\x1a\n') or not 100 < len(raw) <= MAX_COMPACT_SOURCE_BYTES:
            raise ValueError(f'Missing or invalid original PNG: {label}')
        digest = sha256(raw).digest()
        if digest in hashes:
            raise ValueError(f'Duplicate original screen: {label}')
        hashes.add(digest)
        frames.append((label, raw))
    for label, raw in frames:
        emit_compact('D24_' + label.upper().replace('-', '_'), raw, focused=True)
    print(f'D24_REPAIR_VISUAL_CAPTURED scope={scope} count={len(frames)}', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('scope', choices=FRAMES)
    export(parser.parse_args().scope)
