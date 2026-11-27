#!/usr/bin/env python3
"""Print capped PNG screenshots from synthetic Android emulator tests to CI logs.

The emulator action runs each script line independently, so its script input must
invoke this executable as a single shell command instead of embedding a heredoc.
No personal images or built APKs are transmitted or uploaded as artifacts.
"""
from base64 import b64encode
from pathlib import Path
import os

COMPACT = os.environ.get("SPC_COMPACT_VISUAL") == "1"
if COMPACT:
    from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES

SCREENSHOTS = (
    ("DENIED", Path("/tmp/swipe-m06-denied.png")),
    ("LIMITED", Path("/tmp/swipe-m06-limited.png")),
    ("FULL", Path("/tmp/swipe-m06-full.png")),
)
PNG_SIGNATURE = bytes([137, 80, 78, 71, 13, 10, 26, 10])
MAX_BYTES = 220_000

for label, filename in SCREENSHOTS:
    if not filename.is_file():
        raise SystemExit(f"Missing required emulator {label} screenshot: {filename}")
    raw = filename.read_bytes()
    if not raw.startswith(PNG_SIGNATURE):
        raise SystemExit(f"Invalid PNG for emulator state {label}: {filename}")
    if not 100 < len(raw) <= (MAX_COMPACT_SOURCE_BYTES if COMPACT else MAX_BYTES):
        raise SystemExit(
            f"Emulator {label} screenshot length {len(raw)} exceeds max {MAX_BYTES} bytes"
        )
    if COMPACT:
        emit_compact(f"M06_{label}", raw, focused=True)
    else:
        print(f"M06_{label}_PNG_BASE64_BEGIN", flush=True)
        print(b64encode(raw).decode("ascii"), flush=True)
        print(f"M06_{label}_PNG_BASE64_END", flush=True)
        print(f"M06_{label}_PNG_BYTES={len(raw)}", flush=True)
