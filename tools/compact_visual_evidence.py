#!/usr/bin/env python3
"""Bounded, labelled full-frame synthetic screenshots for Actions log transport.

The PNG checked by each caller is still the authoritative capture. WebP is
only a review proxy; its dimensions and encoding are reported, and the audit
must reject a proxy if its details are not readable. No image is cropped,
replaced or uploaded as an artifact.
"""
from base64 import b64encode
from hashlib import sha256
from io import BytesIO

from PIL import Image


MAX_COMPACT_SOURCE_BYTES = 16_000_000
MAX_SOURCE_PIXELS = 6_000_000

def encode_frame(raw, *, focused, detailed=False):
    if len(raw) > MAX_COMPACT_SOURCE_BYTES:
        raise ValueError("Original PNG exceeds bounded compact source size")
    with Image.open(BytesIO(raw)) as source:
        if source.format != "PNG":
            raise ValueError("Expected original PNG")
        if source.width * source.height > MAX_SOURCE_PIXELS:
            raise ValueError("Original PNG exceeds bounded source dimensions")
        source.load()
        frame = source.convert("RGB")

    # WebP is substantially better suited to text-heavy screenshots than
    # 4:4:4 JPEG. Prefer legible, lossless or moderate-quality full frames;
    # adapt dimensions if a complex Android screen exceeds its byte budget.
    # This keeps total transport bounded independently of screenshot entropy.
    limit = 20000 if detailed else 10000 if focused else 3500
    primary = (540, 480, 420, 360) if detailed else (480, 420, 360) if focused else (320, 280, 240, 200)
    fallback = (320, 280, 240, 200, 160, 120, 80, 40) if focused or detailed else (160, 120, 80, 40)
    for widths, qualities in (
        (primary, (None, 86, 72, 60, 48, 36, 24)),
        (fallback, (None, 72, 60, 48, 36, 24, 12, 0)),
    ):
        for width in widths:
            scaled = frame.copy()
            # Preserve the entire image, including taller/narrower displays.
            scaled.thumbnail((width, width * 4), Image.Resampling.LANCZOS)
            for quality in qualities:
                out = BytesIO()
                if quality is None:
                    scaled.save(out, "WEBP", lossless=True, method=4)
                else:
                    scaled.save(out, "WEBP", quality=quality, method=4)
                payload = out.getvalue()
                if len(payload) <= limit:
                    return payload, scaled.size, "lossless" if quality is None else quality
    raise ValueError(f"Unable to fit even a minimal full-frame review proxy within {limit} bytes")


def emit_compact(label, raw, *, focused, detailed=False):
    payload, size, quality = encode_frame(raw, focused=focused, detailed=detailed)
    print(f"{label}_ORIGINAL_PNG_BYTES={len(raw)} SHA256={sha256(raw).hexdigest()}", flush=True)
    print(f"{label}_WEBP_BASE64_BEGIN", flush=True)
    encoded = b64encode(payload).decode("ascii")
    for start in range(0, len(encoded), 1024):
        print(encoded[start:start + 1024], flush=True)
    print(f"{label}_WEBP_BASE64_END", flush=True)
    print(f"{label}_WEBP_BYTES={len(payload)} SIZE={size[0]}x{size[1]} QUALITY={quality}", flush=True)
