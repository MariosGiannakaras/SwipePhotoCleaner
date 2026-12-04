#!/usr/bin/env python3
"""Real cold launch on the disposable recovery emulator, with normal animation scale.

Only synthetic fixtures/Android launcher are recorded. No video or APK is
uploaded; publish five bounded full-frame visual proxies to the job log.
"""
from pathlib import Path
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


def fingerprint(path):
    with Image.open(path) as im:
        w, h = im.size
        # Ignore clock/status/navigation changes when measuring the content.
        normalized = im.convert("RGB").crop((0, h//15, w, h*14//15))
        return normalized.resize((180, 400), Image.Resampling.BILINEAR)


def difference(a, b):
    return sum(ImageStat.Stat(ImageChops.difference(a, b)).mean)


# PNG screencap and the emulator's lossy WebM are different capture
# paths. Compare their spatial content on a common low-pass grid while
# bounding any global RGB conversion bias, rather than compare thin text
# strokes and antialiasing pixel-for-pixel. Keep full-resolution normalized
# fingerprints for the unchanged within-video motion tests.
ENDPOINT_SIZE = (45, 100)
ENDPOINT_MAX_CHANNEL_BIAS = 6
ENDPOINT_MAX_MEAN_ERROR = 10
ENDPOINT_MAX_BAND_ERROR = 18
ENDPOINT_MAX_HEADER_ERROR = 10


def correct_capture_bias(im, bias):
    return Image.merge("RGB", [
        channel.point(lambda value, offset=offset: max(0, min(255, value-offset)))
        for channel, offset in zip(im.split(), bias)
    ])


def verify_endpoint(frame, native, label, check_toolbar=False):
    with Image.open(frame) as video, Image.open(native) as screenshot:
        # Never stretch a cropped, rotated or different-size-aspect display
        # into agreement with a portrait physical screenshot.
        if (video.width >= video.height or
                abs(video.width/video.height - screenshot.width/screenshot.height) > .015):
            raise AssertionError(f"Host {label} has different display aspect ratio")
    observed = fingerprint(frame).resize(ENDPOINT_SIZE, Image.Resampling.BILINEAR)
    expected = fingerprint(native).resize(ENDPOINT_SIZE, Image.Resampling.BILINEAR)
    bias = tuple(round(a-b) for a,b in zip(ImageStat.Stat(observed).mean,
                                         ImageStat.Stat(expected).mean))
    corrected = correct_capture_bias(observed, bias)
    delta = ImageChops.difference(corrected, expected)
    mean_error = sum(ImageStat.Stat(delta).mean)
    w, h = delta.size
    # A globally similar wallpaper/background cannot hide a mismatched
    # dock or incomplete Home body: verify all four horizontal bands.
    bands = tuple(sum(ImageStat.Stat(delta.crop((0, h*i//4, w, h*(i+1)//4))).mean)
                  for i in range(4))
    detail = f"bias={bias} mean={mean_error:.2f} bands={tuple(round(x, 2) for x in bands)}"
    print(f"LAUNCH_ENDPOINT {label} {detail}", flush=True)
    if (max(abs(x) for x in bias) > ENDPOINT_MAX_CHANNEL_BIAS or
            mean_error > ENDPOINT_MAX_MEAN_ERROR or max(bands) > ENDPOINT_MAX_BAND_ERROR):
        raise AssertionError(f"Host recording {label} does not match observed display: {detail}")
    if check_toolbar:
        # Cross-capture toolbar comparison uses the same bounded bias and
        # low-pass resampling. The stricter unadjusted same-video header
        # check used to select early/mid phases remains unchanged.
        toolbar = correct_capture_bias(header_fingerprint(frame).resize(
            (60, 10), Image.Resampling.BILINEAR), bias)
        native_toolbar = header_fingerprint(native).resize((60, 10), Image.Resampling.BILINEAR)
        error = difference(toolbar, native_toolbar)
        print(f"LAUNCH_ENDPOINT {label} toolbar_error={error:.2f}", flush=True)
        if (error > ENDPOINT_MAX_HEADER_ERROR or
                max(ImageStat.Stat(toolbar).stddev) < 5 or
                max(ImageStat.Stat(native_toolbar).stddev) < 5):
            raise AssertionError(f"Host recording {label} does not match actual Home toolbar")


def verify_recording_endpoints(frames, baseline, settled):
    """The host recording must actually span the SAME launcher → Home display."""
    if len(frames) < 20:
        raise AssertionError("Cold-launch recording too short")
    before, after = fingerprint(baseline.path), fingerprint(settled.path)
    if difference(before, after) <= 8:
        raise AssertionError("Native baseline differs insufficiently from ready Home")
    verify_endpoint(frames[0], baseline.path, "launcher")
    verify_endpoint(frames[-1], settled.path, "settled Home", check_toolbar=True)


def console(*args):
    # adb emu may itself exit zero on a console KO; require the acknowledged
    # command, not just the subprocess status.
    output = adb("emu", "screenrecord", *args).decode().strip()
    if not output.splitlines() or output.splitlines()[-1].strip() != "OK" or "KO:" in output:
        raise AssertionError(f"Emulator screenrecord {args[0]} not acknowledged: {output}")
    print(f"HOST_SCREENRECORD {args[0]} {output}", flush=True)


def record_launch(video):
    """Use the host physical-display recorder, not a guest virtual encoder."""
    # The Android emulator console writes the WebM on the host. Record one
    # real cold launch with no concurrent full-resolution guest PNG stream.
    console("start", "--time-limit", "45", str(video))
    try:
        # Capture the launcher before the single genuine cold start. This is
        # only recorder lead-in; no app loading/animation hold.
        time.sleep(1)
        launch = adb("shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
                     "-c", "android.intent.category.LAUNCHER",
                     "-n", APP + "/.MainActivity", timeout=25).decode()
        print(launch, flush=True)
        if "Status: ok" not in launch or "LaunchState: COLD" not in launch:
            raise AssertionError("Expected one genuine cold launch")
        pid = adb("shell", "pidof", APP).decode().strip()
        if not pid.isdecimal():
            raise AssertionError(f"Missing single organizer process: {pid}")
        deadline = time.monotonic() + 10
        while True:
            trace = adb("logcat", "-d", "-v", "epoch", "-s", "SPC_LAUNCH_MOTION:I", "*:S",
                        timeout=5).decode()
            if "HOME_ENTRANCE_END" in trace or time.monotonic() >= deadline:
                events = sequence(trace, pid)
                break
            time.sleep(.20)
        time.sleep(.75)  # recording tail after actual entrance, not a UI delay
    except BaseException:
        try:
            console("stop")
        except Exception as stop_error:
            print(f"HOST_SCREENRECORD_CLEANUP_FAILED: {stop_error}", flush=True)
        raise
    else:
        console("stop")
        return pid, events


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
    # Cover the full recording, not only its first seconds.
    if frames:
        indices = sorted(set(round((len(frames)-1)*i/11) for i in range(12)))
        for group, start in enumerate((0, 6)):
            diagnostic_sheet(f"SPC_LAUNCH_DIAG_VIDEO_{group}", [
                (f"video {i}/15s", frames[i]) for i in indices[start:start+6]])
    if samples:
        origin = events[0][0] if events else samples[0].at
        diagnostic_sheet("SPC_LAUNCH_DIAG_NATIVE_0",
                         [(f"exit {s.at-origin:+.2f}s", s.path) for s in samples])


def decode_frames(video, root):
    subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-i", str(video),
                    "-vf", "fps=15,scale=360:-1", str(root / "frame-%03d.png")], check=True, timeout=30)
    return sorted(root.glob("frame-*.png"))


def verify_ffmpeg():
    """Exercise guest H.264 and the new host WebM decoder before AVD boot."""
    with tempfile.TemporaryDirectory(prefix="spc-ffmpeg-") as name:
        for codec, suffix in (("libx264", ".mp4"), ("libvpx", ".webm")):
            root = Path(name) / codec
            root.mkdir()
            video = root / ("synthetic" + suffix)
            subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi",
                            "-i", "testsrc2=size=540x1200:rate=24", "-t", "2",
                            "-c:v", codec, "-threads", "2", "-pix_fmt", "yuv420p", str(video)],
                           check=True, timeout=30)
            frames = decode_frames(video, root)
            if len(frames) != 30:
                raise AssertionError(f"Expected 30 decoded 15fps frames, found {len(frames)}")
            for frame in (frames[0], frames[-1]):
                with Image.open(frame) as im:
                    if im.size != (360, 800):
                        raise AssertionError(f"Unexpected decoded frame size: {im.size}")
                    im.load()
            print(f"LAUNCH_FFMPEG_PREFLIGHT_PASS codec={codec} frames=30 size=360x800", flush=True)


def run():
    old = {key: adb("shell", "settings", "get", "global", key).decode().strip() for key in SCALES}
    try:
        # Fresh isolated debug app before any journal or permission fixture.
        for key in SCALES:
            adb("shell", "settings", "put", "global", key, "1")
        adb("shell", "pm", "grant", APP, "android.permission.READ_MEDIA_IMAGES")
        adb("shell", "pm", "grant", APP, "android.permission.READ_MEDIA_VIDEO")
        adb("shell", "am", "force-stop", APP)
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        subprocess.run([sys.executable, str(Path(__file__).with_name("check-emulator-display.py")),
                        "--launcher-only"], check=True, timeout=65)
        with tempfile.TemporaryDirectory(prefix="spc-launch-") as name:
            root = Path(name)
            video = root / "launch.webm"
            baseline = native_capture(root / "native-before.png")
            samples, events, frames = [baseline], [], []
            try:
                pid, events = record_launch(video)
                print("LAUNCH_MOTION_TRACE", events, flush=True)
                if not video.is_file() or video.stat().st_size == 0:
                    raise AssertionError("Host screenrecord did not produce its fresh WebM")
                frames = decode_frames(video, root)
                adb("shell", "uiautomator", "dump", "/data/local/tmp/spc-launch-home.xml")
                tree = adb("exec-out", "cat", "/data/local/tmp/spc-launch-home.xml").decode()
                if 'text="Folder sorting"' not in tree or 'text="SwipePhotoCleaner"' not in tree:
                    raise AssertionError("Actual launch did not reach ready Home")
                settled = native_capture(root / "native-settled.png")
                samples.append(settled)
                if baseline.end > events[0][0] or settled.start < events[-1][0]:
                    raise AssertionError("Native endpoint timestamps do not bracket actual launch motion")
                verify_recording_endpoints(frames, baseline, settled)
                chosen = select_frames(frames)
                print(f"LAUNCH_FRAME_SOURCE=host-physical-display indices={chosen}", flush=True)
                labels = ("SPLASH_FIRST", "SPLASH_LAST", "HOME_EARLY", "HOME_MID", "HOME_SETTLED")
                for label, i in zip(labels, chosen):
                    emit_compact("M06_LAUNCH_" + label, frames[i].read_bytes(), focused=True)
                print(f"LAUNCH_MOTION_CAPTURED frames={len(frames)} pid={pid} visual_review=REQUIRED", flush=True)
            except Exception:
                # Best effort diagnostics only. A recorder failure or missing
                # phase must remain fatal, even if a screenshot looks right.
                try:
                    if not frames and video.is_file() and video.stat().st_size:
                        frames = decode_frames(video, root)
                    if len(samples) == 1:
                        samples.append(native_capture(root / "native-after-failure.png"))
                    emit_failure_diagnostics(frames, samples, events)
                except Exception as diagnostic_error:
                    print(f"LAUNCH_DIAGNOSTICS_FAILED: {diagnostic_error}", flush=True)
                raise
    finally:
        try:
            adb("shell", "rm", "-f", "/data/local/tmp/spc-launch-home.xml")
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
