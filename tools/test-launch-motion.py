#!/usr/bin/env python3
"""Host regressions for the real launch trace and bounded frame selector."""
import importlib.util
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


if __name__ == "__main__":
    unittest.main(verbosity=2)
