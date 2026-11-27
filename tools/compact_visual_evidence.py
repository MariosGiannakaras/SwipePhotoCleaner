#!/usr/bin/env python3
"""Bounded, labelled synthetic emulator evidence for the Actions log transport.

Original capture validation stays with each caller. No files leave the runner
except log bytes; the compact JPEG is a full-frame review proxy, not the
pixel-assertion input. Manual log scripts still default to the original PNG.
"""
from base64 import b64encode
from hashlib import sha256
from io import BytesIO

from PIL import Image


def encode_frame(raw, *, focused):
    with Image.open(BytesIO(raw)) as source:
        if source.format != "PNG":
            raise ValueError("Expected original PNG")
        source.load()
        frame = source.convert("RGB")
    # Preserve the entire screen, never crop, overlay or substitute images.
    # Reserve more pixels/bytes for changed screens and high-priority states.
    target, minimum, limit = (420, 360, 10000) if focused else (240, 200, 3500)
    for width in (target, minimum):
        scaled = frame.copy()
        scaled.thumbnail((width, width * 4), Image.Resampling.LANCZOS)
        for quality in (86, 72, 60, 48, 36, 24):
            out = BytesIO()
            scaled.save(out, "JPEG", quality=quality, optimize=True, subsampling=0)
            payload = out.getvalue()
            if len(payload) <= limit:
                return payload, scaled.size, quality
    raise ValueError(f"Compact review frame exceeds {limit} bytes")


def emit_compact(label, raw, *, focused):
    payload, size, quality = encode_frame(raw, focused=focused)
    print(f"{label}_ORIGINAL_PNG_BYTES={len(raw)} SHA256={sha256(raw).hexdigest()}", flush=True)
    print(f"{label}_JPEG_BASE64_BEGIN", flush=True)
    encoded = b64encode(payload).decode("ascii")
    for start in range(0, len(encoded), 1024):
        print(encoded[start:start + 1024], flush=True)
    print(f"{label}_JPEG_BASE64_END", flush=True)
    print(f"{label}_JPEG_BYTES={len(payload)} SIZE={size[0]}x{size[1]} QUALITY={quality}", flush=True)
