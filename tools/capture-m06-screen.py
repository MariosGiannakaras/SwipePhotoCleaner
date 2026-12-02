#!/usr/bin/env python3
"""Capture only when a real Android Compose screen is accessibility-visible.

A fixed sleep previously captured the OS splash icon rather than the application.
No personal media is used; all generated screenshots remain on the ephemeral runner.
"""
import argparse
import re
from pathlib import Path
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.marios.swipephotocleaner"
MARKERS = {
    "DENIED": ("Photo or video access is required to browse your accessible gallery.",
               "Grant photo access", "Grant video access", "Open Android settings"),
    "LIMITED": ("Limited photo access — only selected photos are visible.",),
    "FULL": ("Folder sorting", "Keep / Trash"),
}
BLOCKING_DIALOGS = ("Move photos?", "Move items?", "Move to system trash?")
PNG_SIGNATURE = bytes([137, 80, 78, 71, 13, 10, 26, 10])


def adb(*arguments: str, timeout: float = 15) -> subprocess.CompletedProcess:
    return subprocess.run(
        ["adb", *arguments], capture_output=True, timeout=timeout, check=False
    )


def hierarchy_root() -> ET.Element | None:
    result = adb("shell", "uiautomator", "dump", "/sdcard/swipe-m06-window.xml", timeout=18)
    if result.returncode != 0:
        return None
    result = adb("exec-out", "cat", "/sdcard/swipe-m06-window.xml", timeout=8)
    if result.returncode != 0:
        return None
    try:
        return ET.fromstring(result.stdout.decode("utf-8", errors="replace"))
    except ET.ParseError:
        return None


def hierarchy_text(root: ET.Element | None) -> str:
    if root is None:
        return ""
    return " ".join(
        node.get(field, "")
        for node in root.iter()
        for field in ("text", "content-desc")
    )


def hierarchy() -> str:
    return hierarchy_text(hierarchy_root())


def screen_visible(state: str, visible: str) -> bool:
    return (all(marker in visible for marker in MARKERS[state]) and not any(
        dialog in visible for dialog in BLOCKING_DIALOGS
    ) and (state != "FULL" or MARKERS["LIMITED"][0] not in visible))


def require_stacked_storage(root: ET.Element, state: str) -> None:
    """Check actual native leaf text + geometry in the recovery access states.

    Only photos receive FULL access in the FULL stage; videos remain selected
    only. Both states must use the full-width, vertically stacked layout.
    A matching text-only hierarchy can otherwise accept overlapping labels.
    """
    required = ("storageUsage", "storageDiskTitle", "storageDiskFree", "storageDiskUsed",
                "storagePrimaryLabel", "storageIndexedTitle", "storagePhotoLine", "storageVideoLine")
    nodes = {}
    for tag in required:
        matches = [node for node in root.iter() if node.get("resource-id") == tag]
        if len(matches) != 1:
            raise AssertionError(f"Storage {state}: expected one {tag}, found {len(matches)}")
        nodes[tag] = matches[0]
    def bounds(tag):
        raw = nodes[tag].get("bounds", "")
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", raw)
        if not match:
            raise AssertionError(f"Storage {state}: invalid {tag} bounds {raw}")
        r = tuple(map(int, match.groups()))
        if r[0] >= r[2] or r[1] >= r[3]:
            raise AssertionError(f"Storage {state}: empty {tag} bounds {raw}")
        return r
    rects = {tag: bounds(tag) for tag in required}
    texts = {tag: nodes[tag].get("text", "") for tag in required if tag != "storageUsage"}
    photos, videos = texts["storagePhotoLine"], texts["storageVideoLine"]
    if not (texts["storageDiskTitle"] == "Device storage" and
            texts["storageDiskFree"].endswith(" free") and " used of " in texts["storageDiskUsed"] and
            texts["storagePrimaryLabel"] == "Primary storage" and
            texts["storageIndexedTitle"] == "Indexed media · all volumes" and
            photos.startswith("Photos: ") and videos.startswith("Videos: ") and
            (" (selected only)" in photos) == (state == "LIMITED") and
            " (selected only)" in videos):
        raise AssertionError(f"Storage {state}: wrong native labels {texts}")
    card = rects["storageUsage"]
    for tag in required[1:]:
        left, top, right, bottom = rects[tag]
        if not (card[0] <= left < right <= card[2] and card[1] <= top < bottom <= card[3]):
            raise AssertionError(f"Storage {state}: {tag} lies outside the visible card: {rects}")
    for earlier, later in zip(required[1:], required[2:]):
        if rects[earlier][3] > rects[later][1]:
            raise AssertionError(f"Storage {state}: {earlier} overlaps or is below {later}: {rects}")
    print(f"M06_STORAGE_LAYOUT_PASS state={state} stacked labels={len(texts)} bounds={rects}", flush=True)


def capture(state: str, target: Path) -> None:
    timeout = time.monotonic() + 65
    visible = ""
    attempts = 0
    while time.monotonic() < timeout:
        attempts += 1
        visible = hierarchy()
        # Require the *entire* screen identity. A single control may still be
        # accessible behind a modal or during a transitional Compose frame.
        if screen_visible(state, visible):
            time.sleep(1.8)
            # UI hierarchy may update before the compositor has completed its
            # first full frame; require the identity to survive a second dump.
            stable_root = hierarchy_root()
            stable = hierarchy_text(stable_root)
            if not screen_visible(state, stable):
                time.sleep(1.0)
                continue
            if state in ("LIMITED", "FULL"):
                if stable_root is None:
                    raise AssertionError(f"Storage {state}: missing stable hierarchy")
                require_stacked_storage(stable_root, state)
            shot = adb("exec-out", "screencap", "-p", timeout=12)
            if shot.returncode != 0 or not shot.stdout.startswith(PNG_SIGNATURE):
                raise RuntimeError(f"Android {state} screenshot capture failed")
            # Only an explicitly identified empty Sort should be nearly black.
            # surface. A larger image previously proved to be a stale modal.
            # Fail closed rather than archive a mislabeled screenshot.
            if state == "SORT_EMPTY" and len(shot.stdout) > 140000:
                print("M07_SORT_CAPTURE_REJECTED possible stale modal; "
                      f"png_bytes={len(shot.stdout)}", flush=True)
                time.sleep(1.0)
                continue
            target.write_bytes(shot.stdout)
            print(
                f"M06_UI_READY state={state} attempts={attempts} "
                f"bytes={len(shot.stdout)} path={target}", flush=True
            )
            return
        time.sleep(1.0)
    diagnostic = adb("logcat", "-d", "-s", "AndroidRuntime:E", timeout=8)
    print("M06_UI_TIMEOUT state=" + state + " attempts=" + str(attempts), flush=True)
    print("Last accessible UI text: " + visible[:1200], flush=True)
    if diagnostic.stdout:
        print("AndroidRuntime (tail): " +
              diagnostic.stdout.decode("utf-8", errors="replace")[-2500:], flush=True)
    raise TimeoutError(f"Android Compose {state} UI did not become visible")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("state", choices=tuple(MARKERS))
    parser.add_argument("target", type=Path)
    args = parser.parse_args()
    capture(args.state, args.target)
