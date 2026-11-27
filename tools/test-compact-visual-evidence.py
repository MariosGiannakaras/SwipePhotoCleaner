#!/usr/bin/env python3
"""Synthetic host tests; these are not Android UI evidence."""
import base64
import contextlib
import io
import unittest

from PIL import Image, ImageDraw
from compact_visual_evidence import encode_frame, emit_compact


class CompactVisualTest(unittest.TestCase):
    def setUp(self):
        frame = Image.new("RGB", (1080, 2400), "white")
        draw = ImageDraw.Draw(frame)
        draw.rectangle((0, 0, 1079, 299), fill="red")
        draw.rectangle((0, 2100, 1079, 2399), fill="blue")
        for y in range(400, 2000, 70):
            draw.text((54, y), "Synthetic screen / full frame", fill="black")
        out = io.BytesIO()
        frame.save(out, "PNG")
        self.raw = out.getvalue()

    def test_bounds_and_full_frame(self):
        for focused, limit, minimum in ((True, 10000, 360), (False, 3500, 200)):
            encoded, size, quality = encode_frame(self.raw, focused=focused)
            self.assertLessEqual(len(encoded), limit)
            self.assertGreaterEqual(size[0], minimum)
            self.assertLessEqual(abs(size[1] / size[0] - 2400 / 1080), .01)
            with Image.open(io.BytesIO(encoded)) as image:
                self.assertEqual(image.size, size)
                r, g, b = image.getpixel((size[0] // 2, 5))
                self.assertGreater(r, max(g, b) + 100)
                r, g, b = image.getpixel((size[0] // 2, size[1] - 5))
                self.assertGreater(b, max(r, g) + 100)

    def test_labelled_payload_roundtrip(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            emit_compact("M07_ALBUM_NEXT", self.raw, focused=True)
        lines = output.getvalue().splitlines()
        start = lines.index("M07_ALBUM_NEXT_JPEG_BASE64_BEGIN")
        end = lines.index("M07_ALBUM_NEXT_JPEG_BASE64_END")
        self.assertTrue(all(len(line) <= 1024 for line in lines[start+1:end]))
        self.assertTrue(base64.b64decode("".join(lines[start+1:end]), validate=True).startswith(b"\xff\xd8"))
        self.assertIn("SHA256=", lines[0])

    def test_corrupt_source_rejected(self):
        with self.assertRaises(OSError):
            encode_frame(b"bad image", focused=True)


if __name__ == "__main__":
    unittest.main()
