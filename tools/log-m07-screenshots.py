#!/usr/bin/env python3
"""Encode real UI captures with verified Sort identity; never mislabel them."""
from base64 import b64encode
from pathlib import Path
import os

COMPACT = os.environ.get("SPC_COMPACT_VISUAL") == "1"
if COMPACT:
    from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES

CAPTURES = (
    ("EDITOR", "/tmp/swipe-m07-editor.png"),
    ("SETTINGS", "/tmp/swipe-m07-settings.png"),
    ("REVIEW_EMPTY", "/tmp/swipe-m07-review-empty.png"),
)
SORT_CANDIDATES = (
    ("SORT_EMPTY", "/tmp/swipe-m07-sort-empty.png"),
    ("SORT_NAV_PHOTO", "/tmp/swipe-m07-sort-nav-photo.png"),
)
present = [(label, filename) for label, filename in SORT_CANDIDATES
           if Path(filename).exists()]
if len(present) != 1:
    raise SystemExit("M07 expected exactly one identified Sort screenshot")
CAPTURES += (present[0],)
SIGNATURE = bytes([137, 80, 78, 71, 13, 10, 26, 10])
for label, filename in CAPTURES:
    data = Path(filename).read_bytes()
    if not data.startswith(SIGNATURE) or not 100 < len(data) <= (MAX_COMPACT_SOURCE_BYTES if COMPACT else 400000):
        raise SystemExit(f"M07 invalid/oversize PNG: {label} ({len(data)} bytes)")
    if COMPACT:
        emit_compact(f"M07_{label}", data, focused=True)
    else:
        print(f"M07_{label}_PNG_BASE64_BEGIN", flush=True)
        print(b64encode(data).decode("ascii"), flush=True)
        print(f"M07_{label}_PNG_BASE64_END", flush=True)
        print(f"M07_{label}_PNG_BYTES={len(data)}", flush=True)
