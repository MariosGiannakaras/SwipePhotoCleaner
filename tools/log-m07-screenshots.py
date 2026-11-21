#!/usr/bin/env python3
"""Encode four UI captures into bounded job logs; no artifact quota consumption."""
from base64 import b64encode
from pathlib import Path

CAPTURES = (
    ("EDITOR", "/tmp/swipe-m07-editor.png"),
    ("SETTINGS", "/tmp/swipe-m07-settings.png"),
    ("REVIEW_EMPTY", "/tmp/swipe-m07-review-empty.png"),
    ("SORT_EMPTY", "/tmp/swipe-m07-sort-empty.png"),
)
SIGNATURE = bytes([137, 80, 78, 71, 13, 10, 26, 10])
for label, filename in CAPTURES:
    data = Path(filename).read_bytes()
    if not data.startswith(SIGNATURE) or not 100 < len(data) <= 400000:
        raise SystemExit(f"M07 invalid/oversize PNG: {label} ({len(data)} bytes)")
    print(f"M07_{label}_PNG_BASE64_BEGIN", flush=True)
    print(b64encode(data).decode("ascii"), flush=True)
    print(f"M07_{label}_PNG_BASE64_END", flush=True)
    print(f"M07_{label}_PNG_BYTES={len(data)}", flush=True)
