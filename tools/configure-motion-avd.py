#!/usr/bin/env python3
"""Change only the dedicated temporal-evidence AVD's physical pixel load.

The Pixel 7 profile retains its aspect ratio and logical dp dimensions;
ordinary visual, recovery, permission and provider lanes are untouched.
"""
import re
import sys
from pathlib import Path

OLD = {"hw.lcd.width": "1080", "hw.lcd.height": "2400", "hw.lcd.density": "420"}
NEW = {"hw.lcd.width": "540", "hw.lcd.height": "1200", "hw.lcd.density": "210",
       "skin.name": "540x1200", "skin.path": "_no_skin", "skin.dynamic": "yes",
       "showDeviceFrame": "no"}


def configure(lane, path):
    if lane not in ("connected", "connected-extra", "recovery", "motion", "viewport", "audit-accessibility", "audit-timeout", "audit-performance"):
        raise ValueError(f"Unknown AVD lane: {lane}")
    if lane != "motion":
        return False
    lines = path.read_text().splitlines()
    def entry(line):
        match = re.fullmatch(r"\s*([^=]+?)\s*=\s*(.*?)\s*", line)
        return match.groups() if match else (None, None)
    pairs = [entry(line) for line in lines]
    for key, old in OLD.items():
        values = [value for name, value in pairs if name == key]
        if values != [old]:
            raise ValueError(f"Unexpected original AVD {key}: {values}")
    # Replace the physical profile and skin metadata together, never a guest
    # wm override (which can leave the host framebuffer at full resolution).
    preserved = [line for line, (key, _) in zip(lines, pairs) if key not in NEW]
    path.write_text("\n".join(preserved + [f"{key}={value}" for key, value in NEW.items()]) + "\n")
    print("M07_MOTION_AVD_CONFIG=540x1200 density=210 (same dp as 1080x2400@420)", flush=True)
    return True


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("usage: configure-motion-avd.py LANE CONFIG.INI")
    configure(sys.argv[1], Path(sys.argv[2]))
