#!/usr/bin/env python3
"""Host geometry regressions, not Android screenshot evidence."""
import importlib.util
from pathlib import Path
import unittest
from io import BytesIO
from PIL import Image, ImageDraw

SPEC = importlib.util.spec_from_file_location("viewport", Path(__file__).with_name("verify-photo-viewport.py"))
v = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(v)


def frame(rect=None, hole=False):
    image = Image.new("RGB", (400, 800), (12, 12, 12))
    draw = ImageDraw.Draw(image)
    if rect:
        draw.rectangle(rect, fill=v.COLOR)
    if hole:
        draw.rectangle((130, 350, 260, 420), fill=(0, 0, 0))
    raw = BytesIO()
    image.save(raw, format="PNG")
    raw.seek(0)
    return Image.open(raw)


class ViewportTest(unittest.TestCase):
    def test_exact_native_identity(self):
        uri = "content://media/external_primary/images/media/1"
        node = f'<node resource-id="sortPhoto:{uri}" package="{v.APP}" enabled="true" bounds="[0,100][400,700]"/>'
        self.assertEqual((0, 100, 400, 700), v.native_bounds(f"<hierarchy>{node}</hierarchy>", uri))
        for xml in ("<hierarchy/>", f"<hierarchy>{node}{node}</hierarchy>",
                    f"<hierarchy>{node.replace('true', 'false')}</hierarchy>"):
            with self.assertRaises(ValueError):
                v.native_bounds(xml, uri)

    def test_real_rectangle_geometry(self):
        bounds = (0, 100, 400, 700)
        for dimensions, rect, expected in (
                ((200, 300), (0, 100, 399, 699), [400, 600]),
                ((400, 200), (0, 300, 399, 499), [400, 200]),
                ((200, 200), (0, 200, 399, 599), [400, 400])):
            self.assertEqual(expected, v.measure(frame(rect), bounds, dimensions)["image"])

    def test_missing_cropped_offset_or_obscured_pixels_rejected(self):
        for image in (frame(), frame((0, 100, 399, 699)), frame((0, 190, 399, 589)),
                      frame((10, 210, 389, 589)), frame((0, 200, 399, 599), hole=True)):
            with self.assertRaises(ValueError):
                v.measure(image, (0, 100, 400, 700), (200, 200))

    def test_pattern_rejects_zoom_crop_even_when_stage_aspect_matches(self):
        bounds = (0, 100, 400, 700)
        def patterned(zoom):
            image = Image.new("RGB", (400, 800), (12, 12, 12))
            fixture = Image.new("RGB", (400, 600), v.COLOR)
            draw = ImageDraw.Draw(fixture)
            for color, relative in v.MARKS:
                x1, y1, x2, y2 = relative
                draw.rectangle((int(x1*400), int(y1*600), int(x2*400)-1, int(y2*600)-1), fill=color)
            if zoom:
                fixture = fixture.crop((40, 60, 360, 540)).resize((400, 600))
            image.paste(fixture, (0, 100))
            raw = BytesIO()
            image.save(raw, format="PNG")
            raw.seek(0)
            return Image.open(raw)
        self.assertEqual([400, 600], v.measure(patterned(False), bounds, (200, 300), patterned=True)["image"])
        with self.assertRaises(ValueError):
            v.measure(patterned(True), bounds, (200, 300), patterned=True)

    def test_candidate_cannot_shrink_or_use_unmatched_settings(self):
        before = dict.fromkeys(v.MATCH_KEYS, "same")
        before.update(version=19, fixture_sha256="a" * 64, pattern="corners-v1", display=[400, 800],
                      stage=[400, 600], image=[400, 400])
        after = dict(before, version=20, stage=[400, 610])
        v.compare(before, after)
        for change in (dict(stage=[400, 599]), dict(image=[399, 400]),
                       dict(density=123), dict(font_scale=1.5), dict(display=[400, 801]),
                       dict(version=19), dict(fixture_sha256="b" * 64)):
            with self.assertRaises(ValueError):
                v.compare(before, dict(after, **change))


if __name__ == "__main__":
    unittest.main(verbosity=2)
