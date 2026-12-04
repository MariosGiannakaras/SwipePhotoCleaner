#!/usr/bin/env python3
"""Host regressions for the real launch trace and bounded frame selector."""
import importlib.util
from io import BytesIO
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw, ImageFilter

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

    def test_versioned_splash_theme_requests_icon(self):
        res = Path(__file__).resolve().parents[1] / "app/src/main/res"
        def items(version):
            root = ET.parse(res / version / "themes.xml").getroot()
            return {item.attrib["name"]: item.text for item in root.find("style").findall("item")}
        legacy, current = items("values-v31"), items("values-v33")
        self.assertEqual(current.pop("android:windowSplashScreenBehavior"), "icon_preferred")
        self.assertEqual(current, legacy)
        self.assertEqual(legacy["android:windowSplashScreenAnimatedIcon"], "@drawable/ic_splash_animated")

    def test_bound_and_order_frames(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = [Path(tmp) / f"{i:02}.png" for i in range(32)]
            for i, path in enumerate(paths):
                if 3 <= i <= 6:
                    im = Image.new("RGB", (180, 400), (25, 37, 56))
                    ImageDraw.Draw(im).rectangle((82, 192, 98, 208), fill="white")
                elif i < 17:
                    # Actual #189 loading gap, not Home.
                    im = Image.new("RGB", (180, 400), "#f2f1f5")
                    ImageDraw.Draw(im).rectangle((60, 190, 120, 194), fill="purple")
                else:
                    im = Image.new("RGB", (180, 400), "#f2f1f5")
                    draw = ImageDraw.Draw(im)
                    draw.rectangle((8, 27, 105, 37), fill="black")
                    color = 220 if i < 20 else 160 if i < 23 else 90
                    draw.rectangle((10, 58, 170, 190), fill=(color, color, color))
                im.save(path)
            chosen = motion.select_frames(paths)
            self.assertEqual(chosen[:3], (3, 6, 17))
            self.assertTrue(20 <= chosen[3] < 23)
            self.assertEqual(chosen[-1], 31)
            with self.assertRaises(AssertionError):
                motion.select_frames(paths[:12])
            for i in range(3, 7):
                Image.new("RGB", (180, 400), "#192538").save(paths[i])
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

    def test_host_video_requires_matching_native_launcher_and_ready_home(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            before, after = root / "before.png", root / "after.png"
            Image.new("RGB", (360, 800), "#6f634d").save(before)
            home = Image.new("RGB", (360, 800), "#f2f1f5")
            ImageDraw.Draw(home).rectangle((16, 54, 210, 74), fill="black")
            home.save(after)
            baseline = motion.NativeSample(8, 8.1, before)
            settled = motion.NativeSample(11.9, 12, after)
            frames = [before]*10 + [after]*10
            motion.verify_recording_endpoints(frames, baseline, settled)
            for candidate in ([before]*20, [after]*20, frames[::-1], frames[:10]):
                with self.subTest(candidate=candidate[:1]), self.assertRaises(AssertionError):
                    motion.verify_recording_endpoints(candidate, baseline, settled)
            with self.assertRaises(AssertionError):
                motion.verify_recording_endpoints(frames, baseline, baseline)

    def test_endpoint_accepts_bounded_cross_capture_encoding_differences(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Simulate the same portrait display encoded by different paths:
            # independent high-resolution PNG and downscaled lossy video.
            native = Image.new("RGB", (1080, 2400), "#eeeef2")
            draw = ImageDraw.Draw(native)
            draw.rectangle((50, 165, 650, 218), fill="#17181a")
            draw.rectangle((900, 165, 975, 220), fill="#303036")
            draw.rounded_rectangle((45, 295, 1035, 650), radius=35, fill="#ffffff")
            draw.rectangle((100, 430, 420, 465), fill="#7c69a7")
            draw.rounded_rectangle((45, 700, 500, 835), radius=35, fill="#d9d4e5")
            draw.rounded_rectangle((560, 700, 1035, 835), radius=35, fill="#d9d4e5")
            png, video = root / "native.png", root / "video.webp"
            native.save(png)
            lossy = native.resize((360, 800), Image.Resampling.BILINEAR).filter(
                ImageFilter.GaussianBlur(radius=.65))
            lossy = motion.correct_capture_bias(lossy, (3, 2, 1))
            lossy.save(video, quality=65)
            motion.verify_endpoint(video, png, "settled Home", check_toolbar=True)

    def test_endpoint_rejects_mismatched_region_toolbar_aspect_and_excess_bias(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            expected = Image.new("RGB", (360, 800), "#eeeeee")
            draw = ImageDraw.Draw(expected)
            draw.rectangle((16, 54, 210, 74), fill="#202020")
            # Four spatial bands, one prominent local contrast area.
            draw.rectangle((16, 110, 343, 174), fill="#747474")
            draw.rectangle((16, 410, 343, 474), fill="#747474")
            native = root / "native.png"
            expected.save(native)
            wrong_body = expected.copy()
            draw = ImageDraw.Draw(wrong_body)
            draw.rectangle((16, 110, 343, 174), fill="#eeeeee")
            draw.rectangle((16, 230, 343, 294), fill="#747474")
            # Same global color histogram, wrong location.
            wrong_toolbar = expected.copy()
            draw = ImageDraw.Draw(wrong_toolbar)
            draw.rectangle((16, 54, 210, 74), fill="#eeeeee")
            draw.rectangle((16, 78, 210, 98), fill="#202020")
            cases = {
                "wrong-region": wrong_body,
                "wrong-toolbar": wrong_toolbar,
                "wrong-aspect": expected.resize((360, 650)),
                "excess-bias": motion.correct_capture_bias(expected, (13, 13, 13)),
            }
            for label, im in cases.items():
                with self.subTest(label=label), self.assertRaises(AssertionError):
                    other = root / f"{label}.png"
                    im.save(other)
                    motion.verify_endpoint(other, native, label, check_toolbar=True)

    def test_small_toolbar_mismatch_cannot_hide_in_full_screen_average(self):
        with tempfile.TemporaryDirectory() as tmp:
            native, other = Path(tmp) / "native.png", Path(tmp) / "wrong.png"
            # Small but high-contrast element; global body difference is
            # below the gate, so the separate cross-source toolbar gate
            # must be the assertion that rejects it.
            expected = Image.new("RGB", (360, 800), "#eeeeee")
            ImageDraw.Draw(expected).rectangle((16, 54, 105, 61), fill="#202020")
            expected.save(native)
            observed = Image.new("RGB", expected.size, "#eeeeee")
            ImageDraw.Draw(observed).rectangle((160, 54, 249, 61), fill="#202020")
            observed.save(other)
            motion.verify_endpoint(other, native, "global only")
            with self.assertRaisesRegex(AssertionError, "actual Home toolbar"):
                motion.verify_endpoint(other, native, "settled Home", check_toolbar=True)

    def test_console_requires_real_acknowledgement(self):
        for response in (b"", b"KO: not supported\r\n", b"KO: failure\nOK\n"):
            with self.subTest(response=response), patch.object(motion, "adb", return_value=response):
                with self.assertRaises(AssertionError):
                    motion.console("start", "test.webm")
        with patch.object(motion, "adb", return_value=b"OK\r\n"):
            motion.console("stop")

    def test_host_recorder_cold_launch_once_and_stops(self):
        for mode in ("success", "warm", "failed-start", "missing-events"):
            commands = []
            def fake_adb(*args, **kwargs):
                commands.append(args)
                if args[:2] == ("emu", "screenrecord"):
                    if args[2] == "start" and mode == "failed-start":
                        return b"KO: not supported"
                    return b"OK"
                if args[:3] == ("shell", "am", "start"):
                    return b"Status: ok\nLaunchState: WARM" if mode == "warm" else b"Status: ok\nLaunchState: COLD"
                if args[:2] == ("shell", "pidof"):
                    return b"42"
                if args[0] == "logcat":
                    return (self.trace(names=motion.EXPECTED[1:]) if mode == "missing-events"
                            else self.trace()).encode()
                self.fail(f"Unexpected command {args}")
            with self.subTest(mode=mode), patch.object(motion, "adb", side_effect=fake_adb), patch.object(motion.time, "sleep"):
                if mode == "success":
                    pid, events = motion.record_launch(Path("/tmp/real-test.webm"))
                    self.assertEqual(pid, "42")
                    self.assertEqual(tuple(n for _, n in events), motion.EXPECTED)
                else:
                    with self.assertRaises(AssertionError):
                        motion.record_launch(Path("/tmp/real-test.webm"))
                launches = sum(c[:3] == ("shell", "am", "start") for c in commands)
                stops = sum(c == ("emu", "screenrecord", "stop") for c in commands)
                self.assertEqual(launches, 0 if mode == "failed-start" else 1)
                self.assertEqual(stops, 0 if mode == "failed-start" else 1)


if __name__ == "__main__":
    unittest.main(verbosity=2)
