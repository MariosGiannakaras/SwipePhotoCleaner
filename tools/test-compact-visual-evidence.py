#!/usr/bin/env python3
"""Synthetic host tests; these are not Android UI evidence."""
import ast
import base64
import contextlib
import io
import random
import os
import runpy
import sys
from unittest.mock import patch
from pathlib import Path
from types import SimpleNamespace
import unittest

from PIL import Image, ImageDraw, ImageFont
from compact_visual_evidence import encode_frame, emit_compact
from connected_test_plan import screen_shard


def expected_capture_count(lane):
    node = ast.parse(Path(__file__).with_name("log-m07-device-screens.py").read_text(encoding="utf-8"))
    screens = next(ast.literal_eval(item.value) for item in node.body
                   if isinstance(item, ast.Assign) and
                   any(isinstance(t, ast.Name) and t.id == "SCREEN_IDS" for t in item.targets))
    return len(screen_shard(screens, lane))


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

    def test_detailed_proxy_is_bounded_and_keeps_full_frame(self):
        encoded, size, _ = encode_frame(self.raw, focused=True, detailed=True)
        self.assertLessEqual(len(encoded), 20000)
        self.assertGreaterEqual(size[0], 420)
        self.assertLessEqual(abs(size[1] / size[0] - 2400 / 1080), .05)
        with Image.open(io.BytesIO(encoded)) as frame:
            self.assertEqual(frame.size, size)
            r, g, b = frame.getpixel((frame.width // 2, 5))
            self.assertGreater(r, max(g, b) + 100)
            r, g, b = frame.getpixel((frame.width // 2, frame.height - 5))
            self.assertGreater(b, max(r, g) + 100)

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

    def test_real_transport_accepts_large_raw_only_in_compact_mode(self):
        rng = random.Random(42)
        raw = png(Image.frombytes("RGB", (720, 1280), rng.randbytes(720 * 1280 * 3)))
        self.assertGreater(len(raw), 1_380_134)
        script = Path(__file__).with_name("log-m07-device-screens.py")
        args = [str(script), "--only", "background-operation-progress"]
        response = SimpleNamespace(stdout=raw, stderr=b"", returncode=0)
        with patch.object(sys, "argv", args), patch("subprocess.run", return_value=response):
            with patch.dict(os.environ, {"SPC_COMPACT_VISUAL": "1"}), contextlib.redirect_stdout(io.StringIO()) as output:
                runpy.run_path(str(script), run_name="__main__")
                self.assertIn("M07_FOCUSED_BACKGROUND_OPERATION_PROGRESS_WEBP_BASE64_END", output.getvalue())
            with patch.dict(os.environ, {"SPC_COMPACT_VISUAL": "0"}):
                with self.assertRaises(SystemExit):
                    runpy.run_path(str(script), run_name="__main__")

    def test_gallery_back_diagnostics_are_separate_from_required_frames(self):
        script = Path(__file__).with_name("log-m07-device-screens.py")
        names = ("similarity-heatmap-back", "similarity-heatmap-home", "gallery-compare-back",
                 "similarity-results-transition")
        def response(command, **kwargs):
            if any(command[-1].endswith(f"/{name}-diagnostic.png") for name in names):
                return SimpleNamespace(stdout=self.raw, stderr=b"", returncode=0)
            return SimpleNamespace(stdout=b"", stderr=b"missing", returncode=1)
        args = [str(script), "--shard", "connected-extra", "--allow-missing"]
        with patch("subprocess.run", side_effect=response), patch.dict(os.environ, {"SPC_COMPACT_VISUAL": "1"}):
            with patch.object(sys, "argv", args), contextlib.redirect_stdout(io.StringIO()) as output:
                runpy.run_path(str(script), run_name="__main__")
                evidence = output.getvalue()
        self.assertIn(f"M07_PARTIAL_CAPTURE_COUNT=0/{expected_capture_count('connected-extra')}", evidence)
        for name in names:
            label = name.upper().replace("-", "_")
            self.assertIn(f"M07_DIAGNOSTIC_{label}_WEBP_BASE64_END", evidence)
            self.assertNotIn(f"M07_{label}_WEBP_BASE64_END", evidence)

    def test_native_failure_diagnostic_never_counts_as_required_frame(self):
        script = Path(__file__).with_name("log-m07-device-screens.py")
        def response(command, **kwargs):
            if any(command[-1].endswith(f"/{name}-diagnostic.png") for name in
                   ("background-operation-result", "appearance-navigation", "review-execute", "video-frame", "home-cover", "sort-held-choice", "editor-single")):
                return SimpleNamespace(stdout=self.raw, stderr=b"", returncode=0)
            return SimpleNamespace(stdout=b"", stderr=b"missing", returncode=1)

        with patch("subprocess.run", side_effect=response), patch.dict(os.environ, {"SPC_COMPACT_VISUAL": "1"}):
            args = [str(script), "--shard", "connected", "--allow-missing"]
            with patch.object(sys, "argv", args), contextlib.redirect_stdout(io.StringIO()) as output:
                runpy.run_path(str(script), run_name="__main__")
                evidence = output.getvalue()
            self.assertIn("M07_PARTIAL_CAPTURE_MISSING=background-operation-result", evidence)
            self.assertIn("M07_PARTIAL_CAPTURE_MISSING=review-other-batch-progress", evidence)
            self.assertIn(f"M07_PARTIAL_CAPTURE_COUNT=0/{expected_capture_count('connected')}", evidence)
            for name in ("BACKGROUND_OPERATION_RESULT", "APPEARANCE_NAVIGATION", "REVIEW_EXECUTE", "VIDEO_FRAME", "HOME_COVER", "SORT_HELD_CHOICE", "EDITOR_SINGLE"):
                self.assertIn(f"M07_DIAGNOSTIC_{name}_WEBP_BASE64_END", evidence)
                self.assertNotIn(f"M07_{name}_WEBP_BASE64_END", evidence)
            with patch.object(sys, "argv", [str(script), "--shard", "connected"]):
                with self.assertRaises(SystemExit):
                    runpy.run_path(str(script), run_name="__main__")

    def test_editor_failure_diagnostic_never_counts_as_picker_capture(self):
        script = Path(__file__).with_name("log-m07-device-screens.py")
        def response(command, **kwargs):
            if any(command[-1].endswith(f"/{name}-diagnostic.png") for name in
                   ("pair-editor-navigation", "pair-editor-fields", "review-select-all", "review-execute", "similarity-zoom-a", "similarity-zoom-b", "similarity-identity", "comparison-confirm", "review-checked-tiles", "gallery-compare-split")):
                return SimpleNamespace(stdout=self.raw, stderr=b"", returncode=0)
            return SimpleNamespace(stdout=b"", stderr=b"missing", returncode=1)

        with patch("subprocess.run", side_effect=response), patch.dict(os.environ, {"SPC_COMPACT_VISUAL": "1"}):
            args = [str(script), "--shard", "connected-extra", "--allow-missing"]
            with patch.object(sys, "argv", args), contextlib.redirect_stdout(io.StringIO()) as output:
                runpy.run_path(str(script), run_name="__main__")
                evidence = output.getvalue()
            self.assertIn("M07_PARTIAL_CAPTURE_MISSING=folder-picker-editor", evidence)
            self.assertIn(f"M07_PARTIAL_CAPTURE_COUNT=0/{expected_capture_count('connected-extra')}", evidence)
            for name in ("PAIR_EDITOR_NAVIGATION", "PAIR_EDITOR_FIELDS", "REVIEW_SELECT_ALL", "REVIEW_EXECUTE", "SIMILARITY_ZOOM_A", "SIMILARITY_ZOOM_B", "SIMILARITY_IDENTITY", "COMPARISON_CONFIRM", "REVIEW_CHECKED_TILES", "GALLERY_COMPARE_SPLIT"):
                self.assertIn(f"M07_DIAGNOSTIC_{name}_WEBP_BASE64_END", evidence)
                self.assertNotIn(f"M07_{name}_WEBP_BASE64_END", evidence)
            self.assertNotIn("M07_FOLDER_PICKER_EDITOR_WEBP_BASE64_END", evidence)
            self.assertNotIn("M07_REVIEW_MULTI_SELECTED_WEBP_BASE64_END", evidence)
            self.assertNotIn("M07_SIMILARITY_COMPARE_A_WEBP_BASE64_END", evidence)
            self.assertNotIn("M07_SIMILARITY_COMPARE_B_WEBP_BASE64_END", evidence)
            with patch.object(sys, "argv", [str(script), "--shard", "connected-extra"]):
                with self.assertRaises(SystemExit):
                    runpy.run_path(str(script), run_name="__main__")

    def test_recovery_navigation_uses_independent_keep_trash_on_pairless_home(self):
        # Regression for #138: pairless Home has no Start/Continue sorting
        # text. Use the actual independent action and require Sort identity.
        script = Path(__file__).with_name("capture-m07-basic.py")
        scope = runpy.run_path(str(script))
        # #240 reported both a clickable parent description and a text
        # leaf. Require one exact action and associated visible label.
        import xml.etree.ElementTree as ET
        root = ET.Element("hierarchy")
        action = ET.SubElement(root, "node", {"resource-id": "homeNewPair",
            "clickable": "true", "enabled": "true", "content-desc": "New setup",
            "bounds": "[100,200][240,260]"})
        label = ET.SubElement(action, "node", {"text": "New setup", "bounds": "[120,210][230,250]"})
        center = scope["action_center"]
        self.assertEqual(center(root, "New setup"), (170, 230))
        action.attrib.pop("content-desc")
        self.assertEqual(center(root, "New setup"), (170, 230))
        for key, bad in (("enabled", "false"), ("clickable", "false"), ("bounds", "[100,200][100,260]")):
            old = action.get(key)
            action.set(key, bad)
            with self.assertRaises(AssertionError):
                center(root, "New setup")
            action.set(key, old)
        label.set("text", "Wrong label")
        with self.assertRaises(AssertionError):
            center(root, "New setup")
        label.set("text", "New setup")
        for invalid in ("[0,0][0,0]", "[10,10][30,30]"):
            label.set("bounds", invalid)
            with self.assertRaises(AssertionError):
                center(root, "New setup")
        label.set("bounds", "[120,210][230,250]")
        action.set("text", "New setup")
        action.remove(label)
        self.assertEqual(center(root, "New setup"), (170, 230))
        action.attrib.pop("text")
        action.append(label)
        duplicate = ET.SubElement(root, "node", dict(action.attrib))
        with self.assertRaises(AssertionError):
            center(root, "New setup")
        root.remove(duplicate)
        state = {"screen": "home"}
        screens = {
            "home": "SwipePhotoCleaner Folder sorting Keep / Trash",
            "editor": "Left swipe Right swipe New setup",
            "settings": "Excluded folders Manage access",
            "review": "No pending photos",
            "sort": "No photos to sort Close sorting",
        }
        actions = {"New setup": "editor", "Settings": "settings",
                   "Pending trash (0)": "review", "Keep / Trash": "sort"}
        taps, captured = [], []
        def tap(label):
            taps.append(label)
            state["screen"] = actions[label]
        def capture(identity, target):
            captured.append((state["screen"], identity, target.name))
        globals_ = scope["main"].__globals__
        globals_.update(tap=tap, capture=capture,
            back_to_home=lambda: state.update(screen="home"),
            common={"hierarchy": lambda: screens[state["screen"]],
                    "BLOCKING_DIALOGS": ("Move photos?", "Move items?", "Move to system trash?")})
        with contextlib.redirect_stdout(io.StringIO()):
            scope["main"]()
        self.assertEqual(taps, list(actions))
        self.assertEqual(captured[-1], ("sort", "SORT_EMPTY", "swipe-m07-sort-empty.png"))
        self.assertEqual(state["screen"], "home")

    def test_recovery_permission_identity_requires_current_photo_and_video_controls(self):
        common = runpy.run_path(str(Path(__file__).with_name("capture-m06-screen.py")))
        markers = common["MARKERS"]
        ready = common["screen_visible"]
        source = (Path(__file__).resolve().parents[1] /
                  "app/src/main/java/com/marios/swipephotocleaner/MainActivity.kt").read_text()
        for marker in markers["DENIED"]:
            self.assertIn(f'"{marker}"', source)
        denied = " ".join(markers["DENIED"])
        self.assertTrue(ready("DENIED", denied))
        self.assertFalse(ready("DENIED", denied.replace("Grant video access", "")))
        self.assertFalse(ready("DENIED", "Photo access is required Grant photo access Open Android settings"))
        for state, required in markers.items():
            for dialog in common["BLOCKING_DIALOGS"]:
                self.assertFalse(ready(state, " ".join(required) + " " + dialog))

    def test_recovery_storage_requires_disjoint_stable_native_labels(self):
        import xml.etree.ElementTree as ET
        common = runpy.run_path(str(Path(__file__).with_name("capture-m06-screen.py")))
        verify = common["require_stacked_storage"]
        ready = common["screen_visible"]
        limited = common["MARKERS"]["LIMITED"][0]
        self.assertFalse(ready("FULL", "Folder sorting Keep / Trash " + limited))
        for state in ("LIMITED", "FULL"):
            with self.subTest(state=state):
                root = ET.Element("hierarchy")
                card = ET.SubElement(root, "node", {"resource-id": "storageUsage", "bounds": "[10,20][390,720]"})
                labels = (
                    ("storageDiskTitle", "Device storage"),
                    ("storageDiskFree", "4.5 GB free"),
                    ("storageDiskUsed", "1.7 GB used of 6.2 GB"),
                    ("storagePrimaryLabel", "Primary storage"),
                    ("storageIndexedTitle", "Indexed media · all volumes"),
                    ("storagePhotoLine", "Photos: 0 · 0 B" + (" (selected only)" if state == "LIMITED" else "")),
                    ("storageVideoLine", "Videos: 0 · 0 B (selected only)"),
                )
                for i, (tag, label) in enumerate(labels):
                    ET.SubElement(card, "node", {"resource-id": tag,
                        "text": label, "bounds": f"[20,{30 + 70*i}][320,{62 + 70*i}]"})
                with contextlib.redirect_stdout(io.StringIO()) as output:
                    verify(root, state)
                self.assertIn(f"M06_STORAGE_LAYOUT_PASS state={state}", output.getvalue())
                # Reproduce the observed overlay: semantic identities unchanged
                # but the indexed column is drawn at the disk column's origin.
                indexed = card[4]
                old = indexed.get("bounds")
                indexed.set("bounds", card[0].get("bounds"))
                with self.assertRaisesRegex(AssertionError, "overlaps or is below"):
                    verify(root, state)
                indexed.set("bounds", old)
                # Same text but outside the card or duplicate identity cannot pass.
                indexed.set("bounds", "[0,310][320,342]")
                with self.assertRaisesRegex(AssertionError, "outside the visible card"):
                    verify(root, state)
                indexed.set("bounds", old)
                duplicate = ET.SubElement(card, "node", dict(indexed.attrib))
                with self.assertRaisesRegex(AssertionError, "expected one storageIndexedTitle"):
                    verify(root, state)
                card.remove(duplicate)
                with self.assertRaisesRegex(AssertionError, "wrong native labels"):
                    verify(root, "FULL" if state == "LIMITED" else "LIMITED")
                card.remove(indexed)
                with self.assertRaisesRegex(AssertionError, "expected one storageIndexedTitle"):
                    verify(root, state)

    def test_excessive_source_dimensions_rejected(self):
        with self.assertRaises(ValueError):
            encode_frame(png(Image.new("RGB", (3000, 3000))), focused=True)

    def test_corrupt_source_rejected(self):
        with self.assertRaises(OSError):
            encode_frame(b"bad image", focused=True)


if __name__ == "__main__":
    unittest.main()
