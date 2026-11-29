#!/usr/bin/env python3
"""Capture only when a real Android Compose screen is accessibility-visible.

A fixed sleep previously captured the OS splash icon rather than the application.
No personal media is used; all generated screenshots remain on the ephemeral runner.
"""
import argparse
from pathlib import Path
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "com.marios.swipephotocleaner"
MARKERS = {
    "DENIED": ("Photo or video access is required to browse your accessible gallery.",
               "Grant photo access", "Grant video access", "Open Android settings"),
    "LIMITED": ("Limited photo access — only selected photos are visible.",),
    "FULL": ("Folder pairs", "Keep / Trash"),
}
BLOCKING_DIALOGS = ("Move photos?", "Move items?", "Move to system trash?")
PNG_SIGNATURE = bytes([137, 80, 78, 71, 13, 10, 26, 10])


def adb(*arguments: str, timeout: float = 15) -> subprocess.CompletedProcess:
    return subprocess.run(
        ["adb", *arguments], capture_output=True, timeout=timeout, check=False
    )


def hierarchy() -> str:
    result = adb("shell", "uiautomator", "dump", "/sdcard/swipe-m06-window.xml", timeout=18)
    if result.returncode != 0:
        return ""
    result = adb("exec-out", "cat", "/sdcard/swipe-m06-window.xml", timeout=8)
    if result.returncode != 0:
        return ""
    try:
        root = ET.fromstring(result.stdout.decode("utf-8", errors="replace"))
    except ET.ParseError:
        return ""
    return " ".join(
        node.get(field, "")
        for node in root.iter()
        for field in ("text", "content-desc")
    )


def screen_visible(state: str, visible: str) -> bool:
    return all(marker in visible for marker in MARKERS[state]) and not any(
        dialog in visible for dialog in BLOCKING_DIALOGS
    )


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
            stable = hierarchy()
            if not screen_visible(state, stable):
                time.sleep(1.0)
                continue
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
