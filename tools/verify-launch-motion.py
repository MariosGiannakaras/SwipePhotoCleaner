#!/usr/bin/env python3
"""Real cold launch on the disposable recovery emulator, with normal animation scale.

Only synthetic fixtures/Android launcher are recorded. No video or APK is
uploaded; publish five bounded full-frame visual proxies to the job log.
"""
from pathlib import Path
from PIL import Image, ImageChops, ImageStat
import re
import subprocess
import sys
import tempfile
import time
from compact_visual_evidence import emit_compact

APP = "com.marios.swipephotocleaner"
RECORDING = "/data/local/tmp/spc-launch-motion.mp4"
SCALES = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
EXPECTED = ("SPLASH_EXIT_START", "SPLASH_EXIT_END", "HOME_ENTRANCE_START", "HOME_ENTRANCE_END")


def adb(*args, timeout=20):
    return subprocess.run(["adb", *args], check=True, capture_output=True, timeout=timeout).stdout


def sequence(trace, pid):
    pattern = re.compile(r"^\s*([0-9.]+)\s+" + re.escape(pid) +
                         r"\s+\d+\s+I\s+SPC_LAUNCH_MOTION\s*:\s+(\w+)\s*$")
    events = [(float(m[1]), m[2]) for line in trace.splitlines() if (m := pattern.match(line))]
    if tuple(name for _, name in events) != EXPECTED:
        raise AssertionError(f"Cold launch lacks one ordered native exit and Home entrance: {events}; trace={trace[-3000:]}")
    if not all(a[0] <= b[0] for a, b in zip(events, events[1:])):
        raise AssertionError(f"Non-monotonic launch timestamps: {events}")
    # Neither a collapsed zero-duration animation nor an artificial long hold.
    for a, b, low, high in ((0, 1, .10, 2.0), (2, 3, .25, 3.0)):
        duration = events[b][0] - events[a][0]
        if not low <= duration <= high:
            raise AssertionError(f"Unexpected visible animation interval {duration:.3f}s: {events}")
    return events


def is_splash(im):
    # The existing navy system launch background is intentionally distinct
    # from both organizer themes. Check multiple positions outside the logo,
    # with tolerance for H.264 and the system bars. Require the bright icon.
    im = im.convert("RGB")
    w, h = im.size
    navy = (25, 37, 56)
    points = [(int(w*x), int(h*y)) for x in (.12, .25, .75, .88)
              for y in (.16, .30, .65, .82)]
    matched = sum(all(abs(a-b) <= 23 for a, b in zip(im.getpixel(p), navy)) for p in points)
    icon = im.crop((w*3//8, h*2//5, w*5//8, h*3//5))
    bright = sum(1 for r,g,b in icon.getdata() if r > 165 and g > 165 and b > 165)
    return matched >= 13 and bright >= 8


def select_frames(paths):
    if len(paths) < 20:
        raise AssertionError("Cold-launch recording too short")
    with_images = []
    for i, path in enumerate(paths):
        with Image.open(path) as im:
            if is_splash(im):
                with_images.append(i)
    if len(with_images) < 2:
        raise AssertionError(f"Native splash not visibly captured in multiple frames: {with_images}")
    first, last = with_images[0], with_images[-1]
    if last + 6 >= len(paths):
        raise AssertionError("No complete post-splash frame sequence")
    chosen = (first, last, last+2, last+5, len(paths)-1)
    with Image.open(paths[chosen[-1]]) as end:
        if is_splash(end):
            raise AssertionError("Recording ended on the splash")
        with Image.open(paths[chosen[2]]) as early:
            if sum(ImageStat.Stat(ImageChops.difference(early.convert("RGB"), end.convert("RGB"))).mean) < 1:
                raise AssertionError("No visible post-splash transition in recording")
    return chosen


def decode_frames(video, root):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-i", str(video),
                    "-vf", "fps=15,scale=360:-1", str(root / "frame-%03d.png")], check=True, timeout=30)
    return sorted(root.glob("frame-*.png"))


def verify_ffmpeg():
    """Exercise the actual decoder/filter/PNG path before booting the AVD."""
    with tempfile.TemporaryDirectory(prefix="spc-ffmpeg-") as name:
        root = Path(name)
        video = root / "synthetic.mp4"
        subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi",
                        "-i", "testsrc2=size=540x1200:rate=24", "-t", "2",
                        "-c:v", "libx264", "-threads", "2", "-pix_fmt", "yuv420p", str(video)],
                       check=True, timeout=30)
        frames = decode_frames(video, root)
        if len(frames) != 30:
            raise AssertionError(f"Expected 30 decoded 15fps frames, found {len(frames)}")
        for frame in (frames[0], frames[-1]):
            with Image.open(frame) as im:
                if im.size != (360, 800):
                    raise AssertionError(f"Unexpected decoded frame size: {im.size}")
                im.load()
        print("LAUNCH_FFMPEG_PREFLIGHT_PASS frames=30 size=360x800", flush=True)


def run():
    old = {key: adb("shell", "settings", "get", "global", key).decode().strip() for key in SCALES}
    process = None
    try:
        # This runs after all existing permission/recovery captures on an
        # ephemeral emulator. User gallery, release package and production
        # permissions are not touched.
        for key in SCALES:
            adb("shell", "settings", "put", "global", key, "1")
        adb("shell", "pm", "grant", APP, "android.permission.READ_MEDIA_IMAGES")
        adb("shell", "pm", "grant", APP, "android.permission.READ_MEDIA_VIDEO")
        adb("shell", "am", "force-stop", APP)
        adb("shell", "rm", "-f", RECORDING)
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        with tempfile.TemporaryDirectory(prefix="spc-launch-") as name:
            root = Path(name)
            video = root / "launch.mp4"
            process = subprocess.Popen(["adb", "shell", "screenrecord", "--size", "540x1200",
                                        "--bit-rate", "1500000", "--time-limit", "10", RECORDING],
                                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            # Recording needs to be established before the single cold start.
            time.sleep(1)
            launch = adb("shell", "am", "start", "-W", "-n", APP + "/.MainActivity", timeout=30).decode()
            print(launch, flush=True)
            if "Status: ok" not in launch or "LaunchState: COLD" not in launch:
                raise AssertionError("Expected one genuine cold launch")
            out, err = process.communicate(timeout=20)
            if process.returncode:
                raise AssertionError(f"screenrecord failed: {out!r} {err!r}")
            pid = adb("shell", "pidof", APP).decode().strip()
            if not pid.isdecimal():
                raise AssertionError(f"Missing single organizer process: {pid}")
            trace = adb("logcat", "-d", "-v", "epoch", "-s", "SPC_LAUNCH_MOTION:I", "*:S").decode()
            events = sequence(trace, pid)
            print("LAUNCH_MOTION_TRACE", events, flush=True)
            adb("shell", "uiautomator", "dump", "/data/local/tmp/spc-launch-home.xml")
            tree = adb("exec-out", "cat", "/data/local/tmp/spc-launch-home.xml").decode()
            if 'text="Folder sorting"' not in tree or 'text="SwipePhotoCleaner"' not in tree:
                raise AssertionError("Actual launch did not reach ready Home")
            adb("pull", RECORDING, str(video))
            frames = decode_frames(video, root)
            chosen = select_frames(frames)
            labels = ("SPLASH_FIRST", "SPLASH_LAST", "HOME_EARLY", "HOME_MID", "HOME_SETTLED")
            for label, i in zip(labels, chosen):
                emit_compact("M06_LAUNCH_" + label, frames[i].read_bytes(), focused=True)
            print(f"LAUNCH_MOTION_PASS frames={len(frames)} indices={chosen} pid={pid}", flush=True)
    finally:
        if process and process.poll() is None:
            process.kill()
            process.communicate(timeout=10)
        try:
            adb("shell", "rm", "-f", RECORDING, "/data/local/tmp/spc-launch-home.xml")
        finally:
            for key, value in old.items():
                if value == "null":
                    adb("shell", "settings", "delete", "global", key)
                else:
                    adb("shell", "settings", "put", "global", key, value)


if __name__ == "__main__":
    if sys.argv[1:] == ["--verify-ffmpeg"]:
        verify_ffmpeg()
    elif not sys.argv[1:]:
        run()
    else:
        raise SystemExit("usage: verify-launch-motion.py [--verify-ffmpeg]")
