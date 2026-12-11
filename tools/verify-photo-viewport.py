#!/usr/bin/env python3
"""Measure actual fitted synthetic photo pixels within the native Sort viewport.

Use matched captures of released v0.1.18 and candidate v0.1.19, not mockups.
The fixture is a solid RGB(228,24,183) JPEG with a known aspect ratio.
"""
import argparse
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from PIL import Image, ImageChops

APP = "com.marios.swipephotocleaner"
COLOR = (228, 24, 183)
MATCH_KEYS = ("uri", "width", "height", "density", "font_scale", "night",
              "media_type", "mode", "scope", "insets", "access", "fixture_sha256")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def size(bounds):
    return bounds[2] - bounds[0], bounds[3] - bounds[1]


def native_bounds(xml, uri):
    root = ET.fromstring(xml)
    nodes = [node for node in root.iter("node")
             if node.get("resource-id") == "sortPhoto:" + uri
             and node.get("package") == APP]
    require(len(nodes) == 1, "Missing or ambiguous exact photo viewport")
    node = nodes[0]
    require(node.get("enabled") == "true", "Photo viewport disabled")
    match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", node.get("bounds", ""))
    require(match is not None, "Missing native viewport bounds")
    bounds = tuple(map(int, match.groups()))
    require(min(size(bounds)) > 0, "Empty native viewport")
    return bounds


def measure(frame, bounds, dimensions):
    require(frame.format == "PNG" and frame.width * frame.height <= 8_000_000,
            "Expected bounded native PNG")
    l, t, r, b = bounds
    require(0 <= l < r <= frame.width and 0 <= t < b <= frame.height,
            "Native viewport outside display")
    iw, ih = dimensions
    require(iw > 0 and ih > 0, "Invalid fixture dimensions")
    crop = frame.convert("RGB").crop(bounds)
    channels = ImageChops.difference(crop, Image.new("RGB", crop.size, COLOR)).split()
    mask = ImageChops.lighter(ImageChops.lighter(channels[0], channels[1]), channels[2]).point(
        lambda value: 255 if value <= 12 else 0)
    fit = mask.getbbox()
    require(fit is not None, "No rendered fixture pixels")
    w, h = size(fit)
    filled = mask.histogram()[255]
    require(filled >= .995 * w * h, "Fixture not a solid fitted rectangle")
    sw, sh = size(bounds)
    scale = min(sw / iw, sh / ih)
    require(abs(w - iw * scale) <= 2 and abs(h - ih * scale) <= 2,
            "Rendered fixture is cropped, scaled down, or wrong aspect ratio")
    require(abs(fit[0] + fit[2] - sw) <= 2 and abs(fit[1] + fit[3] - sh) <= 2,
            "Rendered fixture is not centered")
    return {"stage": [sw, sh], "image": [w, h], "pixels": filled}


def compare(baseline, candidate):
    require(baseline.get("version") == 19 and candidate.get("version") == 20,
            "Wrong released/candidate version codes")
    for key in MATCH_KEYS:
        require(key in baseline and key in candidate and baseline[key] == candidate[key],
                "Unmatched capture setting: " + key)
    require(re.fullmatch(r"[0-9a-f]{64}", baseline["fixture_sha256"]) is not None,
            "Invalid fixture checksum")
    require(baseline["display"] == candidate["display"], "Unmatched display size")
    for key in ("stage", "image"):
        require(all(a <= b for a, b in zip(baseline[key], candidate[key])),
                "Photo viewport regression: " + key)
    return {"baseline": baseline, "candidate": candidate}


def capture_record(directory):
    meta = json.loads((directory / "capture.json").read_text())
    bounds = native_bounds((directory / "window.xml").read_text(), meta["uri"])
    with Image.open(directory / "screen.png") as frame:
        return {**meta, "display": list(frame.size),
                **measure(frame, bounds, (meta["width"], meta["height"]))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    args = parser.parse_args()
    result = compare(capture_record(args.baseline), capture_record(args.candidate))
    print("D23_VIEWPORT_MEASURED " + json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
