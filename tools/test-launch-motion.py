#!/usr/bin/env python3
"""Host regressions for the real launch trace and bounded frame selector."""
import importlib.util
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from PIL import Image, ImageDraw

spec = importlib.util.spec_from_file_location("launch_motion", Path(__file__).with_name("verify-launch-motion.py"))
motion = importlib.util.module_from_spec(spec)
spec.loader.exec_module(motion)


class LaunchMotionTest(unittest.TestCase):
    def trace(self, names=motion.EXPECTED, times=(10.0, 10.24, 10.27, 10.78), pid="42"):
        return "\n".join(f"{time:.3f} {pid} 43 I SPC_LAUNCH_MOTION: {name}"
                         for time, name in zip(times, names))

    def test_exact_native_order_and_duration(self):
        events = motion.sequence(self.trace() + "\n" + self.trace(pid="99"), "42")
        self.assertEqual(tuple(n for _, n in events), motion.EXPECTED)

    def test_reject_early_home_duplicate_missing_or_zero_scale(self):
        cases = (self.trace(names=(motion.EXPECTED[0], motion.EXPECTED[2], motion.EXPECTED[1], motion.EXPECTED[3])),
                 self.trace() + "\n" + self.trace(),
                 self.trace(names=motion.EXPECTED[:2]),
                 self.trace(times=(10.0, 10.001, 10.01, 10.011)))
        for trace in cases:
            with self.subTest(trace=trace), self.assertRaises(AssertionError):
                motion.sequence(trace, "42")

    def test_verify_splash_not_only_navy_background(self):
        im = Image.new("RGB", (180, 400), (25, 37, 56))
        self.assertFalse(motion.is_splash(im))
        ImageDraw.Draw(im).rectangle((82, 192, 98, 208), fill="white")
        self.assertTrue(motion.is_splash(im))
        self.assertFalse(motion.is_splash(Image.new("RGB", im.size, (16, 17, 19))))

    def test_bound_and_order_frames(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = [Path(tmp) / f"{i:02}.png" for i in range(24)]
            for i, path in enumerate(paths):
                if 3 <= i <= 6:
                    im = Image.new("RGB", (180, 400), (25, 37, 56))
                    ImageDraw.Draw(im).rectangle((82, 192, 98, 208), fill="white")
                else:
                    im = Image.new("RGB", (180, 400), (70+i*5, 70+i*5, 70+i*5))
                im.save(path)
            self.assertEqual(motion.select_frames(paths), (3, 6, 8, 11, 23))
            with self.assertRaises(AssertionError):
                motion.select_frames(paths[:12])
            for i in range(3, 7):
                Image.new("RGB", (180, 400), "white").save(paths[i])
            with self.assertRaises(AssertionError):
                motion.select_frames(paths)


    def test_device_epoch_bracket_and_png_validation(self):
        im = Image.new("RGB", (360, 800), "navy")
        out = BytesIO()
        im.save(out, "PNG")
        payload = b"100.125000000\n" + out.getvalue() + b"100.250000000\n"
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "native.png"
            sample = motion.parse_native_sample(payload, path)
            self.assertEqual((sample.start, sample.end, sample.at), (100.125, 100.25, 100.1875))
            self.assertEqual(path.read_bytes(), out.getvalue())
            for broken in (payload[1:].replace(b"00.125000000", b"bad"),
                           payload.replace(b"100.250000000", b"99.0"),
                           payload[:-17], b"100.0\nblack\n100.1\n"):
                with self.subTest(payload=broken[:30]), self.assertRaises(AssertionError):
                    motion.parse_native_sample(broken, path)

    def test_native_timeline_with_actual_palette_or_oem_variant(self):
        events = motion.sequence(self.trace(times=(10, 10.40, 10.70, 11.30)), "42")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def write(name, at, im):
                path = root / (name + ".png")
                im.save(path)
                return motion.NativeSample(at-.03, at+.03, path)

            baseline = write("base", 8, Image.new("RGB", (360, 800), "#6f634d"))
            for color in ("#192538", "#e7d8f1"):
                with self.subTest(color=color):
                    images = [Image.new("RGB", (360, 800), color) for _ in range(2)]
                    for i, im in enumerate(images):
                        ImageDraw.Draw(im).rectangle((165+i*4, 385, 195+i*4, 415), fill="white")
                    # Different blocks appear, content changes, and end
                    # state is stable. All pixels are synthetic test data.
                    homes = [Image.new("RGB", (360, 800), "#f2f1f5") for _ in range(3)]
                    for i, im in enumerate(homes):
                        for j in range(i+1):
                            ImageDraw.Draw(im).rectangle((20, 100+j*120, 340, 170+j*120), fill="#8377a9")
                    samples = [write("splash0", 9.6, images[0]), write("splash1", 10.10, images[1]),
                               write("early", 10.82, homes[0]), write("mid", 11.10, homes[1]),
                               write("settled", 11.70, homes[2])]
                    chosen, palette = motion.select_native(samples, baseline, events)
                    self.assertEqual(chosen, tuple(samples))
                    self.assertEqual(palette, color == "#192538")
                    for index in (0, 1, 2, 3, 4):
                        with self.subTest(missing=index), self.assertRaises(AssertionError):
                            motion.select_native(samples[:index] + samples[index+1:], baseline, events)

    def test_native_timeline_rejects_stale_blank_or_missing_phase(self):
        events = motion.sequence(self.trace(times=(10, 10.40, 10.70, 11.30)), "42")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            blank = root / "blank.png"
            Image.new("RGB", (360, 800), "black").save(blank)
            baseline = motion.NativeSample(8, 8.1, blank)
            samples = [motion.NativeSample(t, t+.03, blank)
                       for t in (9.5, 10.1, 10.8, 11.1, 11.8)]
            for candidate, before in ((samples, baseline), (samples[:4], baseline),
                                      (samples, None), (samples[::-1], baseline)):
                with self.subTest(count=len(candidate)), self.assertRaises(AssertionError):
                    motion.select_native(candidate, before, events)


if __name__ == "__main__":
    unittest.main(verbosity=2)
