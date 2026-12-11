#!/usr/bin/env python3
"""Capture real UI screens with explicit, validated Sort content identity.

Prerequisites: the disposable debug APK is installed, READ_MEDIA_IMAGES has been
granted, MainActivity is at Home, and M06 denied/full snapshots have completed.
No real user media and no new application/database fixture manipulation.
"""
from pathlib import Path
import re
import runpy
import time
import xml.etree.ElementTree as ET

common = runpy.run_path(str(Path(__file__).with_name("capture-m06-screen.py")))
adb = common["adb"]
capture = common["capture"]
common["MARKERS"].update({
    "EDITOR": ("Left swipe", "Right swipe", "New setup"),
    "SETTINGS": ("Settings", "Swipe exclusions", "Manage access"),
    "REVIEW_EMPTY": ("No pending photos",),
    "SORT_EMPTY": ("No photos to sort", "Close sorting"),
    "SORT_PHOTO": ("Photo", "Close sorting"),
})


def clickable_center(label: str) -> tuple[int, int]:
    dump = adb("shell", "uiautomator", "dump", "/sdcard/swipe-m07.xml", timeout=18)
    if dump.returncode != 0:
        raise RuntimeError("Could not read Android UI hierarchy for " + label)
    raw = adb("exec-out", "cat", "/sdcard/swipe-m07.xml", timeout=8)
    if raw.returncode != 0:
        raise RuntimeError("Could not retrieve Android UI XML for " + label)
    root = ET.fromstring(raw.stdout.decode("utf-8", errors="replace"))
    return action_center(root, label)


def node_bounds(item: ET.Element) -> tuple[int, int, int, int] | None:
    parts = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", item.get("bounds", ""))
    if parts is None:
        return None
    left, top, right, bottom = map(int, parts.groups())
    return (left, top, right, bottom) if left < right and top < bottom else None


def action_center(root: ET.Element, label: str) -> tuple[int, int]:
    if label == "New setup":
        # Native Compose may export the clickable parent and the visible
        # label as separate nodes. Resolve the actual stable action, never
        # choose arbitrarily between text/content-description matches.
        matches = [item for item in root.iter()
                   if item.get("resource-id") == "homeNewPair"]
        if len(matches) == 1:
            action = matches[0]
            bounds = node_bounds(action)
            def associated(item):
                child = node_bounds(item)
                return (item.get("text") == label and bounds is not None and child is not None
                        and bounds[0] <= child[0] < child[2] <= bounds[2]
                        and bounds[1] <= child[1] < child[3] <= bounds[3])
            if (action.get("clickable") != "true" or action.get("enabled") != "true" or
                    not any(associated(item) for item in action.iter())):
                raise AssertionError("New setup action lacks enabled click or associated exact visible label/bounds")
    else:
        matches = [
            item for item in root.iter()
            if label == item.get("text", "") or label == item.get("content-desc", "")
        ]
    if len(matches) != 1:
        values = [
            (x.get("text", ""), x.get("content-desc", ""))
            for x in root.iter()
            if x.get("text") or x.get("content-desc")
        ]
        raise AssertionError(
            f"Expected one accessible {label!r}, got {len(matches)}. "
            f"Visible sample: {values[:22]}"
        )
    bounds = node_bounds(matches[0])
    if bounds is None:
        raise AssertionError("Invalid or empty Android bounds for " + label + ": " + matches[0].get("bounds", ""))
    left, top, right, bottom = bounds
    return ((left + right) // 2, (top + bottom) // 2)


def tap(label: str) -> None:
    # UI text can appear after activity navigation and recomposition.
    error = None
    for _ in range(12):
        try:
            x, y = clickable_center(label)
            result = adb("shell", "input", "tap", str(x), str(y), timeout=8)
            if result.returncode != 0:
                raise RuntimeError(result.stderr.decode(errors="replace"))
            print(f"M07_NAV tap={label} x={x} y={y}", flush=True)
            return
        except (AssertionError, RuntimeError, ET.ParseError) as exc:
            error = exc
            time.sleep(1.0)
    raise AssertionError(f"Could not navigate to {label}: {error}")


def back_to_home() -> None:
    result = adb("shell", "input", "keyevent", "4", timeout=8)
    if result.returncode != 0:
        raise RuntimeError("Android Back navigation failed")
    # Wait for the Home page before the next navigation.
    end = time.monotonic() + 30
    while time.monotonic() < end:
        visible = common["hierarchy"]()
        if "Folder sorting" in visible and "Keep / Trash" in visible:
            return
        time.sleep(1.0)
    raise TimeoutError("Back did not return to Home")


def main() -> None:
    if "Folder sorting" not in common["hierarchy"]():
        raise AssertionError("M07 capture requires real Home UI before navigation")
    tap("New setup")
    capture("EDITOR", Path("/tmp/swipe-m07-editor.png"))
    back_to_home()
    tap("Settings")
    capture("SETTINGS", Path("/tmp/swipe-m07-settings.png"))
    back_to_home()
    tap("Pending trash (0)")
    capture("REVIEW_EMPTY", Path("/tmp/swipe-m07-review-empty.png"))
    back_to_home()
    # Home now has a dedicated Keep / Trash action independent of saved pairs.
    # The label used for pair start/resume is not visible on this empty Home.
    tap("Keep / Trash")
    # The MediaStore collection may legitimately contain a photo even when
    # the app's own synthetic fixtures were cleaned up. Never assert that
    # the Sort screen is empty or mislabel a populated screen as empty.
    end = time.monotonic() + 30
    sort_state = None
    while time.monotonic() < end:
        visible = common["hierarchy"]()
        blocked = any(dialog in visible for dialog in common["BLOCKING_DIALOGS"])
        if "Close sorting" in visible and not blocked:
            if "No photos to sort" in visible:
                sort_state = "SORT_EMPTY"
                break
            if "Photo" in visible:
                sort_state = "SORT_PHOTO"
                break
        time.sleep(1.0)
    if sort_state is None:
        raise AssertionError("Could not identify empty or populated Sort screen")
    # The instrumentation runner already emits M07_SORT_PHOTO; use a separate
    # identity for this navigation-based capture so consumers never confuse
    # distinct images bearing the same label.
    sort_name = "sort-empty" if sort_state == "SORT_EMPTY" else "sort-nav-photo"
    capture(sort_state, Path(f"/tmp/swipe-m07-{sort_name}.png"))
    back_to_home()
    print("M07_NAVIGATION_CAPTURED editor,settings,review-empty," +
          sort_state.lower(), flush=True)


if __name__ == "__main__":
    main()
