#!/usr/bin/env python3
"""Synthetic host tests; these are not Android UI evidence."""
import base64
import contextlib
import io
import random
import unittest

from PIL import Image, ImageDraw, ImageFont
from compact_visual_evidence import encode_frame, emit_compact


def png(frame):
    out = io.BytesIO()
    frame.save(out, "PNG")
    return out.getvalue()


class CompactVisualTest(unittest.TestCase):
    def setUp(self):
        frame = Image.new("RGB", (1080, 2400), "white")
        draw = ImageDraw.Draw(frame)
        draw.rectangle((0, 0, 1079, 299), fill="red")
        draw.rectangle((0, 2100, 1079, 2399), fill="blue")
        for y in range(400, 2000, 70):
            draw.text((54, y), "Synthetic screen / full frame", fill="black")
        self.raw = png(frame)

    def assert_proxy(self, source, focused, minimum=1):
        limit = 10000 if focused else 3500
        encoded, size, quality = encode_frame(source, focused=focused)
        self.assertLessEqual(len(encoded), limit)
        self.assertGreaterEqual(size[0], minimum)
        self.assertLessEqual(abs(size[1] / size[0] - 2400 / 1080), .05)
        with Image.open(io.BytesIO(encoded)) as image:
            self.assertEqual(image.format, "WEBP")
            self.assertEqual(image.size, size)
            image.load()
            return image.copy(), quality

    def test_bounds_and_full_frame(self):
        for focused, minimum in ((True, 360), (False, 200)):
            image, _ = self.assert_proxy(self.raw, focused, minimum)
            r, g, b = image.getpixel((image.width // 2, 5))
            self.assertGreater(r, max(g, b) + 100)
            r, g, b = image.getpixel((image.width // 2, image.height - 5))
            self.assertGreater(b, max(r, g) + 100)

    def test_dense_android_like_screen(self):
        # Multiple status lines, cards, buttons and photo tiles, unlike the
        # original sparse fixture which missed the real limited-access failure.
        frame = Image.new("RGB", (1080, 2400), "#fff7ff")
        draw = ImageDraw.Draw(frame)
        font = ImageFont.load_default(size=40)
        small = ImageFont.load_default(size=32)
        draw.text((28, 24), "11:28       SwipePhotoCleaner", fill="#201d24", font=font)
        for y in range(160, 2240, 260):
            draw.rounded_rectangle((28, y, 1052, y + 240), radius=25, fill="#e9e1ee")
            for x in (48, 560):
                draw.rectangle((x, y + 20, x + 450, y + 105), fill=(58, 94, 127))
                draw.text((x + 9, y + 113), "Family / Photos / Album", fill="#201d24", font=small)
                draw.text((x + 9, y + 163), "Pending review (12)", fill="#3b294d", font=small)
        for focused, minimum in ((True, 320), (False, 160)):
            self.assert_proxy(png(frame), focused, minimum)

    def test_high_entropy_still_exports(self):
        # Coherent synthetic texture survives resampling; the old fixed
        # size/quality JPEG loop could fail on this sort of input.
        rng = random.Random(1201)
        texture = Image.frombytes("RGB", (540, 1200), rng.randbytes(540 * 1200 * 3))
        frame = texture.resize((1080, 2400), Image.Resampling.NEAREST)
        for focused in (True, False):
            self.assert_proxy(png(frame), focused)

    def test_labelled_payload_roundtrip(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            emit_compact("M07_ALBUM_NEXT", self.raw, focused=True)
        lines = output.getvalue().splitlines()
        start = lines.index("M07_ALBUM_NEXT_WEBP_BASE64_BEGIN")
        end = lines.index("M07_ALBUM_NEXT_WEBP_BASE64_END")
        self.assertTrue(all(len(line) <= 1024 for line in lines[start+1:end]))
        decoded = base64.b64decode("".join(lines[start+1:end]), validate=True)
        self.assertEqual(decoded[:4], b"RIFF")
        self.assertEqual(decoded[8:12], b"WEBP")
        self.assertIn("SHA256=", lines[0])

    def test_corrupt_source_rejected(self):
        with self.assertRaises(OSError):
            encode_frame(b"bad image", focused=True)


if __name__ == "__main__":
    unittest.main()
