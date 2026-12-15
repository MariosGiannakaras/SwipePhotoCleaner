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
        # Another process's prior END must not prematurely terminate the
        # current PID's observation window.
        mixed = self.trace(names=motion.EXPECTED[:2]) + "\n" + self.trace(pid="99")
        self.assertEqual(tuple(n for _, n in motion.trace_events(mixed, "42")), motion.EXPECTED[:2])

    def test_user_accepted_splash_duration_above_two_seconds_is_bounded(self):
        # Actual #198 trace: ordered 2.490s splash, 1.302s Home.
        times = (1796399687.501, 1796399689.991, 1796399690.321, 1796399691.623)
        self.assertEqual(len(motion.sequence(self.trace(times=times), "42")), 4)
        self.assertEqual(len(motion.sequence(self.trace(times=(10., 13., 14., 17.)), "42")), 4)
        for times in ((10., 13.001, 14., 15.), (10., 12.49, 13., 16.001),
                      (10., 10.001, 11., 12.), (10., 12.49, 13., 13.001)):
            with self.subTest(times=times), self.assertRaisesRegex(AssertionError, "Unexpected visible animation interval"):
                motion.sequence(self.trace(times=times), "42")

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
            chosen = motion.select_frames(paths, (.14, .49))
            self.assertEqual(chosen[:3], (3, 6, 17))
            self.assertTrue(20 <= chosen[3] < 23)
            self.assertEqual(chosen[-1], 31)
            with self.assertRaises(AssertionError):
                motion.select_frames(paths[:12], (.14, .49))
            for i in range(3, 7):
                Image.new("RGB", (180, 400), "#192538").save(paths[i])
            with self.assertRaises(AssertionError):
                motion.select_frames(paths, (.14, .49))

    def test_brand_reservation_bounded_and_not_cut_short(self):
        trace = self.trace(times=(10., 11.6, 11.7, 12.21))
        events = motion.sequence(trace, "42")
        def line(ms, at=10.05, pid="42"):
            return f"\n{at} {pid} 43 I SPC_LAUNCH_MOTION: BRAND_REMAINING_MS={ms}"
        self.assertEqual(motion.brand_reservation(trace+line(1200)+line(999, pid="99"), "42", events), 1200)
        self.assertEqual(motion.brand_reservation(trace+line(0), "42", events), 0)
        for extra in ("", line(1701), line(1700), line(0, at=12.), line(0)+line(0)):
            with self.subTest(extra=extra), self.assertRaises(AssertionError):
                motion.brand_reservation(trace+extra, "42", events)

    def test_brand_oracle_requires_real_card_fan_partial_and_complete_arrows(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = [Path(tmp) / f"{i}.png" for i in range(6)]
            for i, phase in enumerate((0, 0, 1, 1, 2, 2)):
                motion.synthetic_brand_frame(phase).save(paths[i])
            a, b, c = motion.select_brand_frames(paths, 0, 5)
            self.assertTrue(a < 2 <= b < 4 <= c)
            # Repeated logo, hard jump and reversed order must not pass.
            for phases in ((2, 2, 2, 2, 2, 2), (0, 0, 0, 2, 2, 2), (2, 2, 1, 1, 0, 0)):
                for path, phase in zip(paths, phases):
                    motion.synthetic_brand_frame(phase).save(path)
                with self.subTest(phases=phases), self.assertRaisesRegex(AssertionError, "No genuine ordered"):
                    motion.select_brand_frames(paths, 0, 5)

    def test_brand_oracle_rejects_missing_arrow_and_static_cards(self):
        with tempfile.TemporaryDirectory() as tmp:
            paths = [Path(tmp) / f"{i}.png" for i in range(3)]
            for i, path in enumerate(paths):
                im = motion.synthetic_brand_frame(i)
                # Right arrow never exists in any of the samples.
                ImageDraw.Draw(im).rectangle((182, 448, 250, 490), fill="#192538")
                im.save(path)
            with self.assertRaisesRegex(AssertionError, "No genuine ordered"):
                motion.select_brand_frames(paths, 0, 2)
            # Full pre-fanned cards with arrows suddenly drawn are not a
            # separate initial card opening.
            im = motion.synthetic_brand_frame(2)
            ImageDraw.Draw(im).rectangle((110, 448, 250, 490), fill="#192538")
            im.save(paths[0])
            for i in (1, 2):
                motion.synthetic_brand_frame(i).save(paths[i])
            with self.assertRaisesRegex(AssertionError, "No genuine ordered"):
                motion.select_brand_frames(paths, 0, 2)

    def test_failure_diagnostics_capture_first_visible_brand_even_without_home(self):
        # Sparse whole-video overviews can skip initial frames altogether.
        # The opening diagnostic must include preceding physical frames
        # and a dense bounded sample, even without a verified Home endpoint.
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            launcher, opening, settled = (root / f"{n}.png" for n in ("launcher", "opening", "settled"))
            Image.new("RGB", (360, 800), "#eeeeee").save(launcher)
            motion.synthetic_brand_frame(0).save(opening)
            motion.synthetic_brand_frame(2).save(settled)
            frames = [launcher]*73 + [opening]*9 + [settled]*80
            with patch.object(motion, "diagnostic_sheet") as sheet:
                motion.emit_failure_diagnostics(frames, [], [], header_region=None)
            calls = [call.args for call in sheet.call_args_list
                     if call.args[0].startswith("SPC_LAUNCH_DIAG_OPENING_")]
            self.assertEqual(len(calls), 2)
            observed = [int(caption.split()[1].split("/")[0])
                        for _, entries in calls for caption, _ in entries]
            self.assertEqual(observed, list(range(69, 91, 2)))
            self.assertEqual([path for _, entries in calls for _, path in entries],
                             [frames[i] for i in observed])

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
            motion.verify_recording_endpoints(frames, baseline, settled, lead_frames=8)
            for candidate in ([before]*20, [after]*20, frames[::-1], frames[:10]):
                with self.subTest(candidate=candidate[:1]), self.assertRaises(AssertionError):
                    motion.verify_recording_endpoints(candidate, baseline, settled, lead_frames=8)
            with self.assertRaises(AssertionError):
                motion.verify_recording_endpoints(frames, baseline, baseline, lead_frames=8)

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

    def test_real_title_geometry_not_fixed_screen_band(self):
        # Reproduce #208: native Home title is at y=13–16%, with an
        # almost blank old crop. Same geometry at two physical densities.
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            native, video, wrong = (root / f"{n}.png" for n in ("native", "video", "wrong"))
            home = Image.new("RGB", (540, 1200), "#eeeef2")
            draw = ImageDraw.Draw(home)
            draw.rectangle((20, 162, 282, 181), fill="#17181a")
            draw.rectangle((475, 162, 493, 181), fill="#17181a")
            draw.rectangle((20, 205, 520, 390), fill="white")
            home.save(native)
            home.resize((360,800), Image.Resampling.BILINEAR).save(video)
            rects = ((20, 205, 520, 390),)*5 + ((20, 156, 300, 190),)
            region = motion.measure_header_region(rects, 540, 1200)
            doubled = tuple(tuple(2*v for v in r) for r in rects)
            self.assertEqual(region, motion.measure_header_region(doubled,1080,2400))
            with self.assertRaisesRegex(AssertionError, "actual Home toolbar"):
                motion.verify_endpoint(video, native, "old crop", check_toolbar=True)
            motion.verify_endpoint(video, native, "real title", check_toolbar=True, header_region=region)
            draw.rectangle((0, 150, 539, 200), fill="#eeeef2")
            home.resize((360,800), Image.Resampling.BILINEAR).save(wrong)
            with self.assertRaises(AssertionError):
                motion.verify_endpoint(wrong, native, "missing title", check_toolbar=True, header_region=region)
            with self.assertRaisesRegex(AssertionError, "does not precede"):
                motion.measure_header_region(rects[:5] + ((20,215,300,245),), 540, 1200)

    def test_native_home_rejects_loading_wrong_package_duplicates_and_geometry(self):
        def xml(photos="Photos: 0 · 0 B", videos="Videos: 0 · 0 B", package=motion.APP,
                duplicate=False, free="5.0 GB free", invalid_bounds=False):
            nodes = [
                ("storageUsage", "", "[10,100][350,250]"),
                ("storageDiskFree", free, "[15,110][140,130]"),
                ("storageDiskUsed", "1.2 GB used of 6.2 GB", "[15,135][140,150]"),
                ("storagePhotoLine", photos, "[150,110][340,130]"),
                ("storageVideoLine", videos, "[150,135][340,150]" if not invalid_bounds else "[350,135][370,150]"),
                ("", "SwipePhotoCleaner", "[10,50][270,80]"),
                ("", "Folder sorting", "[10,310][170,335]"),
                ("", "Choose one or two destination folders to start sorting.", "[10,350][340,380]")]
            root = ET.Element("hierarchy")
            for tag, text, bounds in nodes + ([nodes[3]] if duplicate else []):
                ET.SubElement(root, "node", {"package": package, "resource-id": tag,
                                            "text": text, "bounds": bounds})
            return ET.tostring(root)
        self.assertIsNotNone(motion.home_signature(xml()))
        for candidate in (xml(photos="Photos: checking…"), xml(videos="Videos: unavailable"),
                          xml(photos="Photos: 0 · 0 B (selected only)"), xml(free="Checking storage…"),
                          xml(package="com.android.launcher3"), xml(duplicate=True),
                          xml(invalid_bounds=True), b"<stale"):
            with self.subTest(candidate=candidate[:80]):
                self.assertIsNone(motion.home_signature(candidate))

    def test_stability_wait_observes_dock_change_and_semantic_change_before_return(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            paths = [root / f"{i}.png" for i in range(5)]
            for i, path in enumerate(paths):
                im = Image.new("RGB", (360, 800), "#aaaaaa")
                ImageDraw.Draw(im).rectangle((20, 600 if i == 0 else 680, 340,
                                               650 if i == 0 else 730), fill="black")
                im.save(path)
            samples = [motion.NativeSample(i+10, i+10.1, p) for i,p in enumerate(paths)]
            # Moving dock, stable pixels but changed semantic state, missing
            # sample resets the barrier, then two coherent observations.
            observations = iter([(samples[0], "old"), (samples[1], "old"),
                                 (samples[2], "new"), (None, None),
                                 (samples[3], "new"), (samples[4], "new")])
            with patch.object(motion.time, "sleep"):
                sample, identity = motion.wait_stable_native(root, "test",
                    lambda p: next(observations), 5)
            self.assertEqual((sample, identity), (samples[4], "new"))

    def test_semantic_only_wait_requires_four_consecutive_observations(self):
        # #257: a repeatedly stable stale tree still showed 1.2 GB used,
        # while the actual latest same-process StatFs reading was 1.3 GB.
        # Neither an unchanged stale tree nor a single correct tree passes.
        labels = ("", "5.0 GB free", "1.3 GB used of 6.2 GB", "Photos: 0 · 0 B",
                  "Videos: 0 · 0 B", "SwipePhotoCleaner", "Folder sorting",
                  "Choose one or two destination folders to start sorting.")
        bounds = tuple((0, i, 100, i+1) for i in range(8))
        new = (labels, bounds)
        old = (labels[:2] + ("1.2 GB used of 6.2 GB",) + labels[3:], bounds)
        different = (labels, bounds[:-1] + ((0, 7, 101, 8),))
        disk = motion.LaunchDisk(1797277863.841, 6228115456, 4976685056, *labels[1:3])
        observations = [old]*4 + [new, new, None, new, different, new, new, new, new]
        with patch.object(motion, "observe_home_signature", side_effect=observations) as read, \
             patch.object(motion, "read_launch_disk", return_value=disk) as source, \
             patch.object(motion.time, "sleep"), patch.object(motion, "native_capture") as capture:
            self.assertEqual(motion.wait_stable_home_signature("4979"), (new, disk))
            self.assertEqual(read.call_count, len(observations))
            self.assertEqual(source.call_count, len(observations)-1)
            self.assertTrue(all(call.args == ("4979",) for call in source.call_args_list))
            capture.assert_not_called()

    def test_slow_fresh_home_observations_do_not_add_idle_delay(self):
        # #266 had three old coherent trees, a source transition, then
        # four new coherent trees, the last just past the existing deadline.
        old = (("", "5.0 GB free", "1.2 GB used of 6.2 GB"), ())
        new = (("", "4.9 GB free", "1.4 GB used of 6.2 GB"), ())
        old_disk = motion.LaunchDisk(10, 6228115456, 5004300288, *old[0][1:3])
        new_disk = motion.LaunchDisk(25, 6228115456, 4859625472, *new[0][1:3])
        for duration, passed in ((2.8, True), (3.3, False)):
            with self.subTest(duration=duration):
                clock = [0.]
                observed = iter([old]*4 + [new]*4)
                disks = iter([old_disk]*3 + [new_disk]*5)
                def observe():
                    clock[0] += duration
                    return next(observed)
                with patch.object(motion, "observe_home_signature", side_effect=observe) as read, \
                     patch.object(motion, "read_launch_disk", side_effect=lambda _: next(disks)), \
                     patch.object(motion.time, "monotonic", side_effect=lambda: clock[0]), \
                     patch.object(motion.time, "sleep", side_effect=lambda t: clock.__setitem__(0, clock[0]+t)) as sleep:
                    if passed:
                        self.assertEqual(motion.wait_stable_home_signature("5155"), (new, new_disk))
                        self.assertEqual(read.call_count, 8)
                    else:
                        with self.assertRaisesRegex(AssertionError, "source-coherent"):
                            motion.wait_stable_home_signature("5155")
                    sleep.assert_not_called()

    def test_semantic_wait_never_accepts_missing_or_stale_disk_source(self):
        labels = ("", "5.0 GB free", "1.2 GB used of 6.2 GB", "Photos: 0 · 0 B",
                  "Videos: 0 · 0 B", "SwipePhotoCleaner", "Folder sorting",
                  "Choose one or two destination folders to start sorting.")
        signature = (labels, tuple((0, i, 100, i+1) for i in range(8)))
        mismatch = motion.LaunchDisk(10, 6228115456, 4976685056,
                                     "5.0 GB free", "1.3 GB used of 6.2 GB")
        for disk in (None, mismatch):
            with self.subTest(disk=disk), patch.object(motion, "observe_home_signature", return_value=signature), \
                 patch.object(motion, "read_launch_disk", return_value=disk), \
                 patch.object(motion.time, "monotonic", side_effect=[0, 1, 2, 3, 4, 5, 6]), \
                 patch.object(motion.time, "sleep"), patch.object(motion, "native_capture") as capture:
                with self.assertRaisesRegex(AssertionError, "source-coherent"):
                    motion.wait_stable_home_signature("4979", seconds=5)
                capture.assert_not_called()

    def test_lead_in_allows_observed_dock_settle_but_not_late_or_single_match(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            before, after, wrong, splash = [root / (n+".png") for n in ("before","after","wrong","splash")]
            im = Image.new("RGB", (360, 800), "#76674d")
            ImageDraw.Draw(im).rectangle((20, 690, 340, 730), fill="black")
            im.save(before)
            ImageDraw.Draw(im).rectangle((20, 590, 340, 730), fill="#ffffff")
            im.save(wrong)
            home = Image.new("RGB", (360, 800), "#eeeeee")
            ImageDraw.Draw(home).rectangle((16, 54, 210, 74), fill="black")
            home.save(after)
            im = Image.new("RGB", (360, 800), "#192538")
            ImageDraw.Draw(im).rectangle((150, 360, 210, 440), fill="white")
            im.save(splash)
            baseline, settled = motion.NativeSample(1,1.1,before), motion.NativeSample(5,5.1,after)
            frames = [wrong]*3 + [before]*3 + [splash]*3 + [after]*15
            motion.verify_recording_endpoints(frames, baseline, settled, lead_frames=6)
            for bad, limit in ((frames, 3), ([wrong]*3+[before]+[wrong]+[before]+[splash]+[after]*15, 6),
                               ([wrong]*3+[splash]+[before]*3+[after]*15, 10),
                               (frames[:-1]+[wrong], 6)):
                with self.subTest(limit=limit), self.assertRaises(AssertionError):
                    motion.verify_recording_endpoints(bad, baseline, settled, lead_frames=limit)

    def test_storage_only_motion_is_not_home_group_motion(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            frames = []
            for i in range(32):
                path = root / f"{i:02}.png"
                if i < 4:
                    im = Image.new("RGB", (360, 800), "#192538")
                    ImageDraw.Draw(im).rectangle((150, 360, 210, 440), fill="white")
                else:
                    im = Image.new("RGB", (360, 800), "#eeeeee")
                    draw = ImageDraw.Draw(im)
                    draw.rectangle((16, 54, 210, 74), fill="black")
                    color = 220 if i < 9 else 160 if i < 14 else 90
                    draw.rectangle((16, 120, 340, 210), fill=(color,)*3)
                    draw.rectangle((16, 275, 340, 340), fill="#505050")
                im.save(path)
                frames.append(path)
            # Old whole-body metric accepted storage refresh alone.
            motion.select_frames(frames, (.14,.48))
            with self.assertRaisesRegex(AssertionError, "progressively changing"):
                motion.select_frames(frames, region=(.30,.48))

    def test_non_storage_progress_survives_independent_storage_change(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            frames = []
            for i in range(24):
                path = root / f"{i:02}.png"
                if i < 4:
                    im = Image.new("RGB", (360, 800), "#192538")
                    ImageDraw.Draw(im).rectangle((150, 360, 210, 440), fill="white")
                else:
                    im = Image.new("RGB", (360, 800), "#eeeeee")
                    draw = ImageDraw.Draw(im)
                    draw.rectangle((16, 54, 210, 74), fill="black")
                    # Storage drifts AWAY from its eventual value while
                    # the true non-storage content progresses towards it.
                    storage = 230 if i < 8 else 25 if i < 12 else 230
                    draw.rectangle((10, 100, 350, 235), fill=(storage,)*3)
                    content = 200 if i < 8 else 130 if i < 12 else 45
                    draw.rectangle((20, 260, 340, 310), fill=(content,)*3)
                im.save(path)
                frames.append(path)
            early, middle = motion.select_frames(frames, (.30, .42))[2:4]
            self.assertTrue(4 <= early < 8 <= middle < 12)
            self.assertLess(motion.difference(motion.fingerprint(frames[early]), motion.fingerprint(frames[-1])),
                            motion.difference(motion.fingerprint(frames[middle]), motion.fingerprint(frames[-1])))
            # A repeated intermediate frame is not two stages; neither
            # is the eventual transition after the initial Home window.
            splash = frames[:4]
            settled = frames[-1]
            for bad in (splash + [frames[4]]*20 + [settled]*4,
                        splash + [settled]*(motion.FPS*3+2) + frames[4:12] + [settled]*4,
                        splash + [settled]*24):
                with self.subTest(length=len(bad)), self.assertRaisesRegex(AssertionError, "progressively changing"):
                    motion.select_frames(bad, (.30,.42))

    def test_home_flash_or_reappearance_cannot_be_hidden_by_later_real_motion(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            def frame(name, body=None, icon=False):
                path = root / (name + ".png")
                im = Image.new("RGB", (360, 800), "#eeeeee" if body is not None else "#192538")
                draw = ImageDraw.Draw(im)
                if body is not None:
                    draw.rectangle((16, 54, 210, 74), fill="black")
                    draw.rectangle((20, 260, 340, 310), fill=(body,)*3)
                elif icon:
                    draw.rectangle((150, 360, 210, 440), fill="white")
                im.save(path)
                return path
            logo = frame("logo", icon=True)
            blank = frame("blank")
            early, mid, settled = (frame(name, shade) for name, shade in
                                   (("early", 200), ("mid", 130), ("settled", 45)))
            valid = [logo]*4 + [blank]*4 + [early]*5 + [mid]*5 + [settled]*10
            motion.select_frames(valid, (.30, .42))
            for bad in (
                [logo]*4 + [settled]*6 + [blank]*16 + valid[8:],
                [logo]*4 + [settled]*6 + [early]*5 + [mid]*5 + [settled]*10,
                [logo]*4 + [early]*5 + [logo]*6 + [mid]*5 + [settled]*10,
                [logo]*4 + [early]*5 + [blank]*6 + [mid]*5 + [settled]*10,
            ):
                with self.subTest(length=len(bad)), self.assertRaisesRegex(AssertionError, "not progressively changing"):
                    motion.select_frames(bad, (.30, .42))

    def test_decoder_paths_sort_numerically_and_reject_dirty_destination(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name in ("frame-1000.png", "frame-999.png", "frame-001.png"):
                (root / name).touch()
            self.assertEqual([p.name for p in motion.decoded_paths(root)],
                             ["frame-001.png", "frame-999.png", "frame-1000.png"])
            with patch.object(motion.subprocess, "run") as process:
                with self.assertRaisesRegex(AssertionError, "not empty"):
                    motion.decode_frames(root / "video.webm", root)
                process.assert_not_called()

    def test_console_requires_real_acknowledgement(self):
        for response in (b"", b"KO: not supported\r\n", b"KO: failure\nOK\n"):
            with self.subTest(response=response), patch.object(motion, "adb", return_value=response):
                with self.assertRaises(AssertionError):
                    motion.console("start", "test.webm")
        with patch.object(motion, "adb", return_value=b"OK\r\n"):
            motion.console("stop")

    def test_wrong_physical_resolution_fails_before_decode(self):
        with tempfile.TemporaryDirectory() as name:
            root = Path(name)
            with patch.object(motion.subprocess, "run",
                              return_value=motion.subprocess.CompletedProcess([],0,stdout=b"1080x2400\n")) as command:
                with self.assertRaisesRegex(AssertionError,"Unexpected physical recorder size"):
                    motion.decode_frames(root/"wrong.webm",root,expected_size=motion.CAPTURE_SIZE)
            self.assertEqual(command.call_count,1)

    def test_live_disk_source_evidence(self):
        old = ("", "4.9 GB free", "1.3 GB used of 6.2 GB", "Photos: 0 · 0 B",
               "Videos: 0 · 0 B", "SwipePhotoCleaner", "Folder sorting",
               "Choose one or two destination folders to start sorting.")
        bounds = tuple((0, i, 100, i+1) for i in range(8))
        new = old[:1] + ("4.8 GB free", "1.5 GB used of 6.2 GB") + old[3:]
        before = motion.LaunchDisk(10, 6_240_000_000, 4_940_000_000, *old[1:3])
        after = motion.LaunchDisk(20, 6_240_000_000, 4_760_000_000, *new[1:3])
        self.assertTrue(motion.same_ready_home((old, bounds), (new, bounds), before, after))
        self.assertTrue(motion.same_ready_home((new, bounds), (old, bounds),
            motion.LaunchDisk(10, after.total, after.available, *new[1:3]),
            motion.LaunchDisk(20, before.total, before.available, *old[1:3])))
        for invalid in (
            None, motion.LaunchDisk(9, after.total, after.available, *new[1:3]),
            motion.LaunchDisk(20, after.total+1, after.available, *new[1:3]),
            motion.LaunchDisk(20, after.total, before.available, *new[1:3]),
            motion.LaunchDisk(20, after.total, 4_400_000_000, *new[1:3]),
            motion.LaunchDisk(20, after.total, after.available, *old[1:3]),
        ):
            with self.subTest(invalid=invalid):
                self.assertFalse(motion.same_ready_home((old, bounds), (new, bounds), before, invalid))
        trace = (
            "10.000 42 43 I SPC_LAUNCH_DISK: total=6240000000 available=4940000000 "
            "free=[4.9 GB free] used=[1.3 GB used of 6.2 GB]\n"
            "20.000 42 43 I SPC_LAUNCH_DISK: total=6240000000 available=4760000000 "
            "free=[4.8 GB free] used=[1.5 GB used of 6.2 GB]\n"
            "21.000 99 43 I SPC_LAUNCH_DISK: total=1 available=1 free=[x] used=[y]"
        )
        self.assertEqual(motion.latest_launch_disk(trace, "42"), after)
        self.assertIsNone(motion.latest_launch_disk(trace, "123"))
        self.assertIsNone(motion.latest_launch_disk(trace + "\n22.0 42 43 I SPC_LAUNCH_DISK: invalid", "42"))
        self.assertIsNone(motion.latest_launch_disk(trace.replace("4760000000", "9999999999"), "42"))

    def test_host_recorder_cold_launch_once_and_stops(self):
        for mode in ("success", "storage-drift", "storage-rounded-free", "storage-rounded-used",
                     "storage-rounding-252", "storage-observed-254", "storage-incoherent", "storage-same-direction",
                     "storage-total-change", "storage-large-drift", "media-change", "geometry-change",
                     "warm", "failed-start", "missing-events", "missing-brand", "baseline-fail",
                     "signature-mismatch", "semantic-fail", "stop-fail"):
            commands = []
            def fake_adb(*args, **kwargs):
                commands.append(args)
                if args[:2] == ("emu", "screenrecord"):
                    if args[2] == "start" and mode == "failed-start":
                        return b"KO: not supported"
                    if args[2] == "stop" and mode == "stop-fail":
                        return b"KO: recorder state unknown"
                    return b"OK"
                if args[:3] == ("shell", "am", "start"):
                    return b"Status: ok\nLaunchState: WARM" if mode == "warm" else b"Status: ok\nLaunchState: COLD"
                if args[:2] == ("shell", "pidof"):
                    return b"42"
                if args[0] == "logcat":
                    if "SPC_LAUNCH_DISK:I" in args:
                        self.assertIn("--pid=42", args)
                        read_count = sum(c[0] == "logcat" and "SPC_LAUNCH_DISK:I" in c
                                         for c in commands)
                        first = read_count == 1
                        if mode == "storage-large-drift" and not first:
                            return b""  # uncorroborated changed values must fail
                        raw = {
                            "storage-drift": (6_240_000_000, 4_900_000_000, 4_800_000_000),
                            "storage-rounded-free": (6_160_000_000, 4_851_000_000, 4_849_000_000),
                            "storage-rounded-used": (6_240_000_000, 4_891_000_000, 4_889_000_000),
                            "storage-rounding-252": (6_240_000_000, 4_951_000_000, 4_949_000_000),
                            "storage-observed-254": (6_240_000_000, 4_940_000_000, 4_760_000_000),
                        }
                        total, initial, final = raw.get(mode, (6_240_000_000, 4_940_000_000, 4_840_000_000))
                        labels = (signature if first else endpoint)[0]
                        return (f"{10 if first else 11}.000 42 43 I SPC_LAUNCH_DISK: "
                                f"total={total} available={initial if first else final} "
                                f"free=[{labels[1]}] used=[{labels[2]}]").encode()
                    if "SPC_LAUNCH_BARS:I" in args:
                        self.assertIn("--pid=42", args)
                        return (b"10.25 42 43 I SPC_LAUNCH_BARS: stage=after_remove_after_request"
                                if mode == "success" else b"")
                    trace = self.trace(names=motion.EXPECTED[1:]) if mode == "missing-events" else self.trace()
                    if mode != "missing-brand":
                        trace += "\n10.01 42 43 I SPC_LAUNCH_MOTION: BRAND_REMAINING_MS=0"
                    return trace.encode()
                self.fail(f"Unexpected command {args}")
            with tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                before, after = root / "before.png", root / "after.png"
                Image.new("RGB", (360, 800), "black").save(before)
                Image.new("RGB", (360, 800), "white").save(after)
                baseline = motion.NativeSample(8, 8.1, before)
                settled = motion.NativeSample(11.9, 12, after)
                texts = ("", "4.9 GB free", "1.3 GB used of 6.2 GB", "Photos: 0 · 0 B",
                         "Videos: 0 · 0 B", "SwipePhotoCleaner", "Folder sorting",
                         "Choose one or two destination folders to start sorting.")
                bounds = ((0, 100, 360, 250),) * 5 + ((10, 55, 240, 78), (0, 310, 120, 335), (0, 350, 360, 380))
                signature = (texts, bounds)
                endpoint = signature
                changes = {
                    "storage-drift": ("4.8 GB free", "1.4 GB used of 6.2 GB"),
                    "storage-rounded-free": ("4.8 GB free", "1.3 GB used of 6.2 GB"),
                    "storage-rounded-used": ("4.9 GB free", "1.4 GB used of 6.2 GB"),
                    "storage-rounding-252": ("4.9 GB free", "1.3 GB used of 6.2 GB"),
                    "storage-observed-254": ("4.8 GB free", "1.5 GB used of 6.2 GB"),
                    "storage-incoherent": ("4.8 GB free", "1.2 GB used of 6.2 GB"),
                    "storage-same-direction": ("4.8 GB free", "1.2 GB used of 6.2 GB"),
                    "storage-total-change": ("4.8 GB free", "1.4 GB used of 6.3 GB"),
                    "storage-large-drift": ("4.7 GB free", "1.5 GB used of 6.2 GB"),
                }
                if mode == "storage-rounding-252":
                    signature = (texts[:1] + ("5.0 GB free", texts[2]) + texts[3:], bounds)
                if mode == "storage-same-direction":
                    signature = (texts[:1] + ("5.0 GB free", texts[2]) + texts[3:], bounds)
                    changes[mode] = ("4.9 GB free", "1.2 GB used of 6.2 GB")
                if mode in changes:
                    endpoint = (texts[:1] + changes[mode] + texts[3:], bounds)
                elif mode == "media-change":
                    endpoint = (texts[:3] + ("Photos: 1 · 1 B",) + texts[4:], bounds)
                elif mode == "geometry-change":
                    endpoint = (texts, bounds[:-1] + ((0, 350, 359, 380),))
                samples = []
                recorder_clean = [True]
                def observe(root, label, observer, seconds):
                    commands.append(("native", label))
                    if mode == "baseline-fail" and label == "launcher":
                        raise AssertionError("independent baseline failed")
                    return (baseline, "launcher") if label == "launcher" else (settled, endpoint)
                def semantics(pid):
                    commands.append(("semantic", "home"))
                    self.assertEqual(pid, "42")
                    if mode == "semantic-fail":
                        raise AssertionError("no coherent Home")
                    return (("different", signature[1]) if mode == "signature-mismatch" else signature,
                            motion.read_launch_disk(pid))
                with self.subTest(mode=mode), patch.object(motion, "adb", side_effect=fake_adb), patch.object(motion.time, "sleep"), patch.object(motion, "wait_stable_native", side_effect=observe), patch.object(motion, "wait_stable_home_signature", side_effect=semantics):
                    if mode in ("success", "storage-drift", "storage-rounded-free",
                                "storage-rounded-used", "storage-rounding-252", "storage-observed-254"):
                        pid, events, lead, region, header_region = motion.record_launch(root / "real-test.webm", samples, recorder_clean)
                        self.assertEqual(pid, "42")
                        self.assertEqual(tuple(n for _, n in events), motion.EXPECTED)
                        self.assertEqual(samples, [baseline, settled])
                        self.assertGreater(lead, 1)
                        self.assertEqual(region[0],250/800)
                        self.assertAlmostEqual(region[1],380/800+1/150)
                        self.assertEqual(header_region, (49.25/800, 83.75/800))
                        start_index = next(i for i,c in enumerate(commands) if c[:3] == ("emu", "screenrecord", "start"))
                        stop_index = commands.index(("emu", "screenrecord", "stop"))
                        self.assertLess(commands.index(("native", "launcher")), start_index)
                        self.assertLess(start_index, commands.index(("semantic","home")))
                        self.assertLess(commands.index(("semantic","home")), stop_index)
                        self.assertLess(stop_index, commands.index(("native","home")))
                        bar_reads = [i for i,c in enumerate(commands)
                                     if c[0] == "logcat" and "SPC_LAUNCH_BARS:I" in c]
                        self.assertEqual(len(bar_reads), 1)
                        self.assertLess(stop_index, bar_reads[0])
                        self.assertLess(bar_reads[0], commands.index(("native","home")))
                        disk_reads = [i for i,c in enumerate(commands)
                                      if c[0] == "logcat" and "SPC_LAUNCH_DISK:I" in c]
                        self.assertEqual(len(disk_reads), 2)
                        self.assertLess(commands.index(("semantic","home")), disk_reads[0])
                        self.assertLess(disk_reads[0], stop_index)
                        self.assertLess(commands.index(("native","home")), disk_reads[1])
                    else:
                        with self.assertRaises(AssertionError):
                            motion.record_launch(root / "real-test.webm", samples, recorder_clean)
                starts = [c for c in commands if c[:3] == ("emu", "screenrecord", "start")]
                self.assertEqual(len(starts), 0 if mode == "baseline-fail" else 1)
                if starts:
                    self.assertEqual(starts[0][3:7], ("--size", "540x1200", "--time-limit",
                                                    str(motion.RECORD_LIMIT_SECONDS)))
                launches = sum(c[:3] == ("shell", "am", "start") for c in commands)
                stops = sum(c == ("emu", "screenrecord", "stop") for c in commands)
                self.assertEqual(launches, 0 if mode in ("failed-start","baseline-fail") else 1)
                self.assertEqual(stops, 0 if mode in ("failed-start","baseline-fail") else 1)
                self.assertEqual(recorder_clean[0], mode not in ("failed-start","stop-fail"))
                if not recorder_clean[0]:
                    self.assertNotIn(("native","home"), commands)
                    self.assertFalse(any(c[0] == "logcat" and "SPC_LAUNCH_BARS:I" in c
                                         for c in commands))


    def test_navigation_contrast_measures_core_and_rejects_bad_reference(self):
        def strip(bg, fg, y=54):
            im = Image.new("RGB", (540, 72), bg)
            ImageDraw.Draw(im).rectangle((200, y-2, 340, y+2), fill=fg)
            return im
        def full(im):
            native = Image.new("RGB", (540, 1200), "#eeeeee")
            native.paste(im, (0, 1128))
            return native
        settled = strip("#f2f1f5", "#555555")
        grey = strip("#767676", "white")
        low = strip("#767676", "#999999")
        hidden = strip("#767676", "#767676")
        dark = strip("#767676", "#151515")
        unequal = grey.copy()
        ImageDraw.Draw(unequal).rectangle((0, 0, 180, 71), fill="black")
        native, video, y, values = motion.summarize_navigation_contrast(
            {0: grey, 1: low, 2: hidden, 3: dark, 4: unequal, 5: settled}, full(settled))
        self.assertEqual(y, 54)
        self.assertGreater(native[0], 4.5)
        self.assertEqual(native, video)
        self.assertGreater(values[0][0], 4.5)
        self.assertTrue(1 < values[1][0] < 3)
        self.assertEqual(values[2], (1., "indeterminate"))
        self.assertGreaterEqual(values[3][0], 3)
        self.assertIsNone(values[4])
        for bad in (strip("#f2f1f5", "#555555", y=60), strip("#f2f1f5", "white"), hidden):
            with self.subTest(reference=bad), self.assertRaises(AssertionError):
                motion.summarize_navigation_contrast({0: grey, 1: settled}, full(bad))
        reversed_reference = strip("#151515", "white")
        with self.assertRaisesRegex(AssertionError, "polarity mismatch"):
            motion.summarize_navigation_contrast({0: grey, 1: settled}, full(reversed_reference))

    def test_navigation_contrast_real_codec_and_sparse_endpoint(self):
        def full(bg, fg):
            im = Image.new("RGB", (540, 1200), "#eeeeee")
            draw = ImageDraw.Draw(im)
            draw.rectangle((0, 1128, 539, 1199), fill=bg)
            draw.rectangle((200, 1180, 340, 1184), fill=fg)
            return im
        settled = full("#f2f1f5", "#555555")
        grey = full("#767676", "white")
        low = full("#767676", "#999999")
        hidden = full("#767676", "#767676")
        dark = full("#767676", "#151515")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            frames = [settled, grey, grey, low, hidden, dark] + [grey]*6 + [settled]
            for i, im in enumerate(frames):
                im.save(root / f"nav-{i:03}.png")
            video = root / "nav.webm"
            motion.subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
                "-framerate", "2", "-i", str(root / "nav-%03d.png"), "-c:v", "libvpx",
                "-threads", "2", "-pix_fmt", "yuv420p", str(video)], check=True, timeout=30)
            with patch.object(motion, "FPS", 2):
                strips = motion.decode_navigation_strips(video, (0, 1, 2, 3, 12))
                self.assertEqual(list(strips), list(range(1, 9)) + [12])
                _, _, _, values = motion.summarize_navigation_contrast(strips, settled)
                self.assertGreater(values[2][0], 3)
                self.assertLess(values[3][0], 3)
                self.assertLess(values[4][0], 1.1)
                self.assertGreater(values[12][0], 4.5)
                with patch("builtins.print") as output:
                    motion.report_navigation_contrast(video, (0, 1, 2, 3, 12), root / "nav-012.png")
                self.assertIn("status=LOW", output.call_args.args[0])
                self.assertIn("rgb_left_core_right=", output.call_args.args[0])


if __name__ == "__main__":
    unittest.main(verbosity=2)
