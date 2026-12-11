#!/usr/bin/env python3
"""Measure actual fitted synthetic photo pixels within the native Sort viewport.

Use matched captures of released v0.1.18 and candidate v0.1.19, not mockups.
The fixture has a magenta background and four distinct inset corner marks.
"""
import argparse
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

from PIL import Image, ImageChops

APP = "com.marios.swipephotocleaner"
COLOR = (228, 24, 183)
MARKS = (((20, 210, 65), (.08, .08, .20, .20)),
         ((28, 55, 225), (.80, .08, .92, .20)),
         ((244, 206, 25), (.08, .80, .20, .92)),
         ((30, 220, 225), (.80, .80, .92, .92)))
MATCH_KEYS = ("uri", "width", "height", "density", "font_scale", "night",
              "media_type", "mode", "scope", "insets", "access", "fixture_sha256", "pattern",
              "scope_video_uri", "scope_video_sha256", "destinations")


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


def color_mask(image, color, tolerance=12):
    channels = ImageChops.difference(image, Image.new("RGB", image.size, color)).split()
    return ImageChops.lighter(ImageChops.lighter(channels[0], channels[1]), channels[2]).point(
        lambda value: 255 if value <= tolerance else 0)


def measure(frame, bounds, dimensions, patterned=False):
    require(frame.format == "PNG" and frame.width * frame.height <= 8_000_000,
            "Expected bounded native PNG")
    l, t, r, b = bounds
    require(0 <= l < r <= frame.width and 0 <= t < b <= frame.height,
            "Native viewport outside display")
    iw, ih = dimensions
    require(iw > 0 and ih > 0, "Invalid fixture dimensions")
    crop = frame.convert("RGB").crop(bounds)
    mask = color_mask(crop, COLOR)
    fit = mask.getbbox()
    require(fit is not None, "No rendered fixture pixels")
    w, h = size(fit)
    filled = mask.histogram()[255]
    if patterned:
        union = mask
        for color, relative in MARKS:
            marker = color_mask(crop, color, tolerance=18)
            actual = marker.getbbox()
            require(actual is not None, "Missing fixture corner mark")
            expected = (fit[0] + relative[0] * w, fit[1] + relative[1] * h,
                        fit[0] + relative[2] * w, fit[1] + relative[3] * h)
            tolerance = max(3, .015 * min(w, h))
            require(all(abs(a - e) <= tolerance for a, e in zip(actual, expected)),
                    "Fixture corner mark displaced or clipped")
            require(marker.histogram()[255] >= .85 * size(actual)[0] * size(actual)[1],
                    "Fixture corner mark obscured")
            union = ImageChops.lighter(union, marker)
        filled = union.histogram()[255]
        require(filled >= .97 * w * h, "Patterned fixture obscured")
    else:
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
    require(baseline["pattern"] == "corners-v1", "Required corner pattern missing")
    require(baseline["display"] == candidate["display"], "Unmatched display size")
    for key in ("stage", "image"):
        require(all(a <= b for a, b in zip(baseline[key], candidate[key])),
                "Photo viewport regression: " + key)
    return {"baseline": baseline, "candidate": candidate}


def capture_record(directory):
    meta = json.loads((directory / "capture.json").read_text())
    require(meta.get("pattern") == "corners-v1", "Required corner pattern missing")
    bounds = native_bounds((directory / "window.xml").read_text(), meta["uri"])
    with Image.open(directory / "screen.png") as frame:
        return {**meta, "display": list(frame.size),
                **measure(frame, bounds, (meta["width"], meta["height"]), patterned=True)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    args = parser.parse_args()
    result = compare(capture_record(args.baseline), capture_record(args.candidate))
    print("D23_VIEWPORT_MEASURED " + json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
