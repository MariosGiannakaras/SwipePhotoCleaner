#!/usr/bin/env python3
"""Real cold launch on the disposable recovery emulator, with normal animation scale.

Only synthetic fixtures/Android launcher are recorded. No video or APK is
uploaded; publish five bounded full-frame visual proxies to the job log.
"""
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from io import BytesIO
from PIL import Image, ImageChops, ImageDraw, ImageStat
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


def header_fingerprint(path):
    with Image.open(path) as im:
        w, h = im.size
        # The settled Home toolbar is unchanged during its body entrance.
        # Exclude status bar and storage; never label a loading spinner Home.
        return im.convert("RGB").crop((w*3//100, h*65//1000, w*97//100, h*119//1000)).resize(
            (180, 30), Image.Resampling.BILINEAR)


def same_home_header(path, reference):
    return difference(header_fingerprint(path), reference) <= 8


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
    end = len(paths)-1
    with Image.open(paths[end]) as settled:
        if is_splash(settled):
            raise AssertionError("Recording ended on the splash")
    header = header_fingerprint(paths[end])
    if max(ImageStat.Stat(header).stddev) < 5:
        raise AssertionError("Settled Home toolbar not visibly present")
    reference = fingerprint(paths[end])
    # The gap from native exit to loaded Home is variable. Select frames
    # by the observed toolbar and progressive real body pixels, not a fixed
    # offset from the last splash (which could still be the loading route).
    candidates = []
    for i in range(last+1, end):
        if same_home_header(paths[i], header):
            delta = difference(fingerprint(paths[i]), reference)
            if delta >= .30:
                candidates.append((i, delta))
    pairs = [(early, mid) for early in candidates for mid in candidates
             if 1 <= mid[0]-early[0] <= 45 and early[1] >= 1
             and early[1]-mid[1] >= .30]
    if not pairs:
        raise AssertionError("No two progressively changing visible Home frames")
    early, mid = min(pairs, key=lambda pair: (pair[0][0], abs(pair[1][1] - pair[0][1]/2)))
    return first, last, early[0], mid[0], end


@dataclass(frozen=True)
class NativeSample:
    start: float
    end: float
    path: Path

    @property
    def at(self):
        return (self.start + self.end) / 2


def parse_native_sample(raw, path):
    # One exec-out command, no host/device clock assumption. Android's date
    # brackets the actual physical-display screenshot in logcat epoch time.
    header, sep, remainder = raw.partition(b"\n")
    trailer = re.search(rb"([0-9]+\.[0-9]+)\r?\n$", remainder)
    if not sep or not re.fullmatch(rb"[0-9]+\.[0-9]+\r?", header) or not trailer:
        raise AssertionError("Native capture lacks device epoch timestamps")
    png = remainder[:trailer.start()]
    if not png.startswith(b"\x89PNG\r\n\x1a\n") or not png.endswith(b"IEND\xaeB\x60\x82"):
        raise AssertionError("Native capture lacks a complete PNG")
    start, end = float(header), float(trailer[1])
    if not 0 <= end - start <= 5:
        raise AssertionError(f"Invalid native capture interval: {start}, {end}")
    with Image.open(BytesIO(png)) as im:
        im.load()
        if im.width < 360 or im.height < im.width:
            raise AssertionError(f"Unexpected portrait native screenshot: {im.size}")
    path.write_bytes(png)
    return NativeSample(start, end, path)


def native_capture(path):
    return parse_native_sample(
        adb("exec-out", "date +%s.%N; screencap -p; date +%s.%N", timeout=5), path)


def sample_native(root):
    # Independent physical-display PNGs during the SAME cold launch. Bound
    # duration/count; never re-launch or alter app timing to obtain a sample.
    deadline = time.monotonic() + 7
    samples = []
    error = None
    for i in range(40):
        if time.monotonic() >= deadline:
            break
        try:
            samples.append(native_capture(root / f"native-{i:03d}.png"))
        except (AssertionError, OSError, subprocess.SubprocessError) as exc:
            error = str(exc)
            break
        time.sleep(.015)
    return samples, error


def fingerprint(path):
    with Image.open(path) as im:
        w, h = im.size
        # Ignore clock/status/navigation changes when measuring the content.
        normalized = im.convert("RGB").crop((0, h//15, w, h*14//15))
        return normalized.resize((180, 400), Image.Resampling.BILINEAR)


def difference(a, b):
    return sum(ImageStat.Stat(ImageChops.difference(a, b)).mean)


def select_native(samples, baseline, events):
    exit_start, exit_end, home_start, home_end = (event[0] for event in events)
    if baseline is None or baseline.end > exit_start:
        raise AssertionError("Missing pre-launch native baseline")
    # Reject temporally ambiguous screenshots rather than guess their phase.
    samples = [sample for sample in samples if sample.end - sample.start <= .60]
    if any(a.end > b.start for a, b in zip(samples, samples[1:])):
        raise AssertionError("Nonmonotonic native screenshot intervals")
    settled = [sample for sample in samples if sample.start >= home_end + .15]
    if not settled:
        raise AssertionError("No native screenshot after Home entrance")
    end = settled[-1]
    reference = fingerprint(end.path)
    before = fingerprint(baseline.path)
    images = {sample.path: fingerprint(sample.path) for sample in samples}
    # A splash witness requires both actual icon pixels and exit timing.
    # A uniform navy starting window was the observed #189 product failure.
    splash = [sample for sample in samples
              if exit_start - 1.5 <= sample.at <= exit_end
              and sample.end <= exit_end + .10
              and difference(images[sample.path], before) > 4
              and difference(images[sample.path], reference) > 4
              and max(ImageStat.Stat(images[sample.path]).stddev) > 2]
    palette = []
    for sample in splash:
        with Image.open(sample.path) as im:
            if is_splash(im):
                palette.append(sample)
    if len(palette) < 2:
        raise AssertionError("No two actual icon-bearing native splash frames")
    pairs = [(first, last) for first in palette for last in palette
             if first.end <= last.start and last.at >= exit_start - .25
             and difference(images[first.path], images[last.path]) <
                 difference(images[last.path], reference)]
    if not pairs:
        raise AssertionError("No two distinct-in-time native splash phase candidates")
    first, last = min(pairs, key=lambda pair: (abs(pair[1].at - exit_start), pair[0].at))
    header = header_fingerprint(end.path)
    if max(ImageStat.Stat(header).stddev) < 5:
        raise AssertionError("Settled Home toolbar not visibly present")
    home = [sample for sample in samples
            if sample.start >= exit_end and home_start - .12 <= sample.at <= home_end + .05
            and same_home_header(sample.path, header)]
    pairs = [(early, mid) for early in home for mid in home
             if early.end <= mid.start and last.end <= early.start
             and difference(images[early.path], reference) >= 1
             and difference(images[early.path], images[mid.path]) >= .3
             and difference(images[mid.path], reference) >= .30
             and difference(images[early.path], reference) -
                 difference(images[mid.path], reference) >= .30]
    if not pairs:
        raise AssertionError("No two visibly changing native Home phase candidates")
    early, mid = min(pairs, key=lambda pair: abs(pair[0].at - (home_start+.10)) +
                     abs(pair[1].at - (home_start+.38)))
    chosen = (first, last, early, mid, end)
    return chosen, True


def diagnostic_sheet(label, entries):
    # Only for a failed capture: log full-frame thumbnails, labelled with
    # their time/index. Never masquerade as the five passing evidence labels.
    if not entries:
        return
    sheet = Image.new("RGB", (480, 550 * ((len(entries)+1)//2)), "#252525")
    draw = ImageDraw.Draw(sheet)
    for i, (caption, path) in enumerate(entries):
        x, y = (i % 2)*240, (i//2)*550
        draw.text((x+4, y+4), caption, fill="white")
        with Image.open(path) as im:
            thumb = im.convert("RGB")
            thumb.thumbnail((240, 526), Image.Resampling.LANCZOS)
            sheet.paste(thumb, (x+(240-thumb.width)//2, y+20))
    out = BytesIO()
    sheet.save(out, "PNG")
    emit_compact(label, out.getvalue(), focused=True)


def emit_failure_diagnostics(frames, samples, events):
    for group, start in enumerate((0, 6)):
        indices = sorted(set(min(len(frames)-1, i*8) for i in range(start, start+6))) if frames else []
        diagnostic_sheet(f"SPC_LAUNCH_DIAG_VIDEO_{group}", [(f"video {i}/15s", frames[i]) for i in indices])
    if samples:
        origin = events[0][0] if events else samples[0].at
        targets = [-1.0, -.5, -.2, 0, .2, .4, .6, .8, 1, 1.2, 1.5, 2.0]
        nearest = sorted(set(min(range(len(samples)), key=lambda i: abs(samples[i].at-origin-t)) for t in targets))
        for group, start in enumerate((0, 6)):
            diagnostic_sheet(f"SPC_LAUNCH_DIAG_NATIVE_{group}",
                             [(f"exit {samples[i].at-origin:+.2f}s", samples[i].path)
                              for i in nearest[start:start+6]])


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
        # This runs on a fresh isolated debug app before any recovery
        # fixtures are created; the caller uninstalls it and independently
        # checks restored animation scales before continuing. No user media.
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
            process = subprocess.Popen(["adb", "shell", "screenrecord", "--verbose", "--size", "540x1200",
                                        "--bit-rate", "1500000", "--time-limit", "10", RECORDING],
                                       stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            # Recording needs to be established before the single cold start.
            time.sleep(1)
            baseline = None
            try:
                baseline = native_capture(root / "native-before.png")
            except (AssertionError, OSError, subprocess.SubprocessError) as exc:
                print(f"NATIVE_CAPTURE_BASELINE_FAILED: {exc}", flush=True)
            with ThreadPoolExecutor(max_workers=1) as executor:
                future = executor.submit(sample_native, root)
                # Launcher semantics, but no --splashscreen-show-icon override:
                # the packaged app theme must itself request the icon.
                launch = adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
                             "-c", "android.intent.category.LAUNCHER",
                             "-n", APP + "/.MainActivity", timeout=30).decode()
                samples, sampling_error = future.result(timeout=13)
            print(launch, flush=True)
            print(f"NATIVE_CAPTURE_COUNT={len(samples)} error={sampling_error}", flush=True)
            if "Status: ok" not in launch or "LaunchState: COLD" not in launch:
                raise AssertionError("Expected one genuine cold launch")
            out, err = process.communicate(timeout=20)
            if process.returncode:
                raise AssertionError(f"screenrecord failed: {out!r} {err!r}")
            print(f"SCREENRECORD_INFO {out[-2000:]!r} {err[-2000:]!r}", flush=True)
            pid = adb("shell", "pidof", APP).decode().strip()
            if not pid.isdecimal():
                raise AssertionError(f"Missing single organizer process: {pid}")
            trace = adb("logcat", "-d", "-v", "epoch", "-s", "SPC_LAUNCH_MOTION:I", "*:S").decode()
            adb("pull", RECORDING, str(video))
            frames = decode_frames(video, root)
            try:
                events = sequence(trace, pid)
            except AssertionError:
                emit_failure_diagnostics(frames, samples, [])
                raise
            print("LAUNCH_MOTION_TRACE", events, flush=True)
            adb("shell", "uiautomator", "dump", "/data/local/tmp/spc-launch-home.xml")
            tree = adb("exec-out", "cat", "/data/local/tmp/spc-launch-home.xml").decode()
            if 'text="Folder sorting"' not in tree or 'text="SwipePhotoCleaner"' not in tree:
                emit_failure_diagnostics(frames, samples, events)
                raise AssertionError("Actual launch did not reach ready Home")
            if len(frames) < 20:
                raise AssertionError("Cold-launch video too short")
            # Prefer real timestamped native-display evidence. The video
            # remains an independent second source; retain the strict old
            # classifier if direct sampling was too slow for both phases.
            labels = ("SPLASH_FIRST", "SPLASH_LAST", "HOME_EARLY", "HOME_MID", "HOME_SETTLED")
            try:
                native, palette = select_native(samples, baseline, events)
            except AssertionError as native_error:
                print(f"NATIVE_CAPTURE_SELECTION_FAILED: {native_error}", flush=True)
                try:
                    chosen = select_frames(frames)
                except AssertionError:
                    emit_failure_diagnostics(frames, samples, events)
                    raise
                paths = [frames[i] for i in chosen]
                print(f"LAUNCH_FRAME_SOURCE=video indices={chosen}", flush=True)
            else:
                paths = [sample.path for sample in native]
                print(f"LAUNCH_FRAME_SOURCE=native palette_match={palette} "
                      f"intervals={[(sample.start, sample.end) for sample in native]}", flush=True)
            for label, path in zip(labels, paths):
                emit_compact("M06_LAUNCH_" + label, path.read_bytes(), focused=True)
            # The independent Phase 3 visual inspection must explicitly confirm
            # the logo, two Home phases and final state from these proxies.
            print(f"LAUNCH_MOTION_CAPTURED frames={len(frames)} pid={pid} visual_review=REQUIRED", flush=True)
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
