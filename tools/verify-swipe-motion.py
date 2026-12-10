#!/usr/bin/env python3
"""Independent host display recording for the two real native swipe releases.

Only the test-owned blue/yellow fixture is recorded. No guest readbacks during
the release, manual frame clock, video upload, interpolation or retry.
"""
import json
import re
import signal
import subprocess
import sys
import tempfile
import time
from dataclasses import dataclass
from pathlib import Path
from PIL import Image, ImageDraw
from io import BytesIO
from compact_visual_evidence import emit_compact

DIRECTIONS = ("right", "left")
MARKER_ROOT = "/data/local/tmp/spc-d15"
RECORD_LIMIT = 30
CAPTURE_SIZE = (540, 1200)  # pinned 1080x2400 display; still above 360px oracle raster
EVENT = re.compile(r"real-release host phase=(held|accepted) direction=(right|left)(?: callbackMs=(\d+))?\s*$")


def adb(*args, timeout=15):
    return subprocess.run(["adb", *args], check=True, capture_output=True, timeout=timeout).stdout


def console(*args):
    response = adb("emu", "screenrecord", *args).decode().strip()
    if not response.splitlines() or response.splitlines()[-1].strip() != "OK" or "KO:" in response:
        raise AssertionError(f"Host swipe recorder {args[0]} not acknowledged: {response}")
    print(f"SWIPE_HOST_RECORDER {args[0]} {response}", flush=True)


def marker_path(direction, phase):
    assert direction in DIRECTIONS and phase in ("ready", "result")
    return f"{MARKER_ROOT}-{direction}-{phase}"


def ack(direction, phase, value):
    assert value in ("READY", "PASS", "FAIL")
    adb("shell", f"printf '%s\\n' {value} > {marker_path(direction, phase)}")


def wait_event(stream, direction, phase, seconds):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        offset = stream.tell()
        line = stream.readline()
        if not line or not line.endswith("\n"):
            stream.seek(offset)
            time.sleep(.05)
            continue
        match = EVENT.search(line)
        if match:
            if match[1] != phase or match[2] != direction:
                raise AssertionError(f"Unexpected or duplicate real swipe event: {line.strip()}")
            if (phase == "accepted") != (match[3] is not None):
                raise AssertionError(f"Missing/unexpected accepted timestamp: {line.strip()}")
            return int(match[3]) if match[3] is not None else None
    raise AssertionError(f"Timed out waiting for real swipe event {direction}/{phase}")


@dataclass(frozen=True)
class Frame:
    at: float
    path: Path
    marker: str
    blue: int
    yellow: int
    mixed: int
    mixed_blue: float
    total: int


def inspect_frame(path, at):
    with Image.open(path) as source:
        im = source.convert("RGB")
    if im.width != 360 or not 1.8 < im.height / im.width < 2.5:
        raise AssertionError(f"Unexpected portrait swipe frame dimensions {im.size}")
    # Test-only fixed bottom-center marker is outside the photo region.
    # Magenta=held/unaccepted, cyan=accepted callback; no color in the
    # fixture's blue/yellow blend can satisfy these marker thresholds.
    pixels = im.crop((im.width*44//100, im.height*80//100,
                      im.width*56//100, im.height*98//100)).getdata()
    magenta = cyan = 0
    for r, g, b in pixels:
        magenta += r >= 160 and g <= 100 and b >= 160
        cyan += r <= 100 and g >= 160 and b >= 160
    marker = "held" if magenta >= 40 and cyan < 20 else "accepted" if cyan >= 40 and magenta < 20 else "unknown"
    # Same central physical-photo region / thresholds as the previous
    # PixelCopy classifier, normalized to its 180x360 sampling raster.
    im = im.resize((180, 360), Image.Resampling.BILINEAR)
    blue = yellow = mixed = blue_sum = total = 0
    for y in range(180, 252, 3):
        for x in range(18, 162, 3):
            r, g, b = im.getpixel((x, y))
            blue += b >= 220 and r <= 40 and g <= 40
            yellow += r >= 220 and g >= 220 and b <= 40
            if (25 <= r <= 230 and 25 <= g <= 230 and 25 <= b <= 230
                    and abs(r-g) < 25 and 220 <= r+b <= 285):
                mixed += 1
                blue_sum += b
            total += 1
    return Frame(at, path, marker, blue, yellow, mixed, blue_sum/mixed if mixed else 0, total)


def decode(video, destination, *, expected_size=None):
    if not video.is_file() or not video.stat().st_size:
        raise AssertionError("Missing fresh host swipe video")
    metadata = subprocess.run(
        ["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_frames",
         "-show_entries", "stream=width,height:frame=best_effort_timestamp_time", "-of", "json", str(video)],
        capture_output=True, check=True, timeout=45)
    recording = json.loads(metadata.stdout)
    if expected_size is not None:
        sizes = [(s.get("width"), s.get("height")) for s in recording.get("streams", [])]
        if sizes != [expected_size]:
            raise AssertionError(f"Unexpected physical recorder size: {sizes}, expected {expected_size}")
        print(f"SWIPE_HOST_RECORDING_SIZE={sizes[0]}", flush=True)
    times = [float(f["best_effort_timestamp_time"]) for f in recording["frames"]]
    if not 3 <= len(times) <= 3600 or not all(a < b for a,b in zip(times,times[1:])):
        raise AssertionError("Missing, ambiguous or non-monotonic original video frame timestamps")
    if times[-1] - times[0] > RECORD_LIMIT + 1:
        raise AssertionError("Swipe recording exceeds bounded capture")
    destination.mkdir()
    subprocess.run(["ffmpeg", "-nostdin", "-n", "-hide_banner", "-loglevel", "error",
                    "-i", str(video), "-vf", "scale=360:-1", "-vsync", "0",
                    "-frames:v", str(len(times)), str(destination / "frame-%04d.png")],
                   check=True, timeout=45)
    paths = sorted(destination.glob("frame-*.png"))
    if len(paths) != len(times):
        raise AssertionError(f"Timestamp/frame identity mismatch {len(times)}/{len(paths)}")
    return [inspect_frame(p, at-times[0]) for p, at in zip(paths, times)]


def select(frames, callback_ms):
    if not 0 <= callback_ms <= 500:
        raise AssertionError(f"Native accept callback exceeds bound {callback_ms} ms")
    accepted_index = next((i for i,f in enumerate(frames) if f.marker == "accepted"), None)
    if accepted_index is None:
        raise AssertionError("No visible accepted-callback marker")
    held = next((f for f in reversed(frames[:accepted_index]) if f.marker == "held"
                 and f.blue > f.total/10 and f.yellow > f.total/10 and f.mixed < f.total/20), None)
    if held is None:
        raise AssertionError("No physically held opaque blue/yellow frame before acceptance")
    accepted = frames[accepted_index]
    if any(f.marker == "held" for f in frames[accepted_index+1:]):
        raise AssertionError("Accepted marker reverted within a single release")
    progressive = []
    for f in frames[accepted_index:]:
        # Preserve the 500ms observable transition window and charge the
        # actual measured native callback latency against it; original video
        # timestamps only. Display marker is the first visible acceptance,
        # not a claim of exact guest/host clock synchronization.
        if (f.at-held.at > .500 or f.at-accepted.at + callback_ms/1000 > .500):
            break
        if f.marker == "accepted" and f.mixed > f.total/30:
            if not progressive or f.mixed_blue < progressive[-1].mixed_blue-8:
                progressive.append(f)
    if len(progressive) < 3 or progressive[-1].at-progressive[0].at < .025:
        raise AssertionError(f"Need >=3 distinct chronological real display blends in 500ms: {progressive}")
    def sharp_yellow(f):
        return (f.marker == "accepted" and f.yellow > f.total*.9
                and f.blue < f.total/40 and f.mixed < f.total/40)

    first_qualified = next((f for f in frames if f.at > progressive[-1].at and sharp_yellow(f)), None)
    if first_qualified is None or not sharp_yellow(frames[-1]):
        raise AssertionError("No genuine settled yellow endpoint after the blends")
    # Keep the existing first-qualified and final-frame checks. Export the
    # actual recorded tail, not an earlier threshold-qualified transition
    # image that may still show the edge of the retiring card.
    chosen = (held, progressive[0], progressive[len(progressive)//2], progressive[-1], frames[-1])
    return chosen


def describe(f):
    return f"{f.at:.3f}:{f.marker}:{f.blue}/{f.yellow}/{f.mixed}/{f.mixed_blue:.1f}"


def diagnostics(direction, frames):
    # Bounded physical frame samples: no passing labels on failure.
    candidates = [i for i,f in enumerate(frames) if f.marker == "accepted"]
    start = max(0, candidates[0]-2) if candidates else 0
    # Preserve the measured wall-clock sequence past the held/accepted
    # marker as well. A sparse contact sheet can miss the delayed first blend
    # (#210); never interpolate or select these as passing frames.
    if frames:
        end = frames[start].at + 1.25
        recorded = [f for f in frames[start:start+48] if f.at <= end]
        print(f"SWIPE_HOST_FAILURE_FRAME_TRACE direction={direction} " +
              ",".join(map(describe, recorded)), flush=True)
    indices = list(range(start, min(start+8, len(frames))))
    if frames and len(frames)-1 not in indices:
        indices.append(len(frames)-1)
    if not indices:
        return
    sheet = Image.new("RGB", (180*3, 425*((len(indices)+2)//3)), "#222222")
    draw = ImageDraw.Draw(sheet)
    for position,i in enumerate(indices):
        x,y = 180*(position%3), 425*(position//3)
        with Image.open(frames[i].path) as im:
            thumb = im.convert("RGB")
            thumb.thumbnail((180,395))
            sheet.paste(thumb,(x,y+24))
        draw.text((x+3,y+3), describe(frames[i])[:30],fill="white")
    out = BytesIO()
    sheet.save(out, "PNG")
    emit_compact(f"SPC_REAL_RELEASE_{direction.upper()}_DIAGNOSTIC",out.getvalue(),focused=True)


def watch(trace, root):
    root.mkdir(exist_ok=True)
    adb("shell", "rm", "-f", *(marker_path(d,p) for d in DIRECTIONS for p in ("ready","result")))
    with trace.open() as stream:
        (root / "ready").touch()
        for direction in DIRECTIONS:
            online = False
            decode_started = False
            frames = []
            video = root / f"{direction}.webm"
            try:
                wait_event(stream, direction, "held", 42*60 if direction == "right" else 60)
                online = True
                # Encode only a half-resolution physical display, not a smaller
                # emulator display. Keep the existing classifier raster and time bounds.
                console("start", "--size", "540x1200", "--time-limit", str(RECORD_LIMIT), str(video))
                time.sleep(.45)  # Test lead-in only; real pointer is still held.
                ack(direction,"ready","READY")
                callback_ms = wait_event(stream,direction,"accepted",25)
                # Record the actual settled endpoint directly, never require
                # guest PixelCopy or claim it settled merely because time passed.
                time.sleep(1.8)
                console("stop")
                online = False
                decode_started = True
                frames = decode(video, root / direction, expected_size=CAPTURE_SIZE)
                chosen = select(frames, callback_ms)
                print(f"SWIPE_HOST_FRAME_TRACE direction={direction} callbackMs={callback_ms} "
                      f"frames={len(frames)} selected=" + ",".join(map(describe,chosen)),flush=True)
                for label, frame in zip(("HELD","BLEND_1","BLEND_2","BLEND_3","SETTLED"),chosen):
                    emit_compact(f"SPC_REAL_RELEASE_{direction.upper()}_{label}",frame.path.read_bytes(),focused=True)
                ack(direction,"result","PASS")
            except BaseException:
                if online:
                    try:
                        console("stop")
                    except Exception as error:
                        print(f"SWIPE_HOST_RECORDER_CLEANUP_FAILED: {error}",flush=True)
                try:
                    # Unblock the instrumented test before optional diagnostic
                    # encoding, while preserving the original failure.
                    ack(direction,"ready","FAIL")
                    ack(direction,"result","FAIL")
                    if not decode_started and video.is_file() and video.stat().st_size:
                        # The guest can fail before issuing its accepted event;
                        # preserve the actual existing recording as diagnostics
                        # instead of losing it at the missing handshake.
                        decode_started = True
                        frames = decode(video, root / direction, expected_size=CAPTURE_SIZE)
                    if frames:
                        diagnostics(direction,frames)
                except Exception as error:
                    print(f"SWIPE_HOST_FAILURE_REPORT_FAILED: {error}",flush=True)
                raise
    print("SWIPE_HOST_BOTH_DIRECTIONS_PASS",flush=True)


def assert_motion_display():
    # Physical and logical geometry must agree; a guest-only resize is not
    # a reduced physical framebuffer. No unexpected override is accepted.
    size = adb("shell", "wm", "size").decode().strip()
    density = adb("shell", "wm", "density").decode().strip()
    if size != "Physical size: 540x1200" or density != "Physical density: 210":
        raise AssertionError(f"Unexpected motion AVD geometry: {size!r}, {density!r}")
    with Image.open(BytesIO(adb("exec-out", "screencap", "-p"))) as image:
        if image.size != CAPTURE_SIZE or image.format != "PNG":
            raise AssertionError(f"Unexpected physical motion display capture: {image.size}")
    print("M07_MOTION_DISPLAY=540x1200 density=210", flush=True)


def calibrate(root):
    """Test the real display+encoder independently before testing the app."""
    package = "com.marios.swipephotocleaner.m06fixture"
    assert_motion_display()
    adb("shell", "am", "force-stop", package)
    frames = []
    video = root / "calibration.webm"
    try:
        started = adb("shell", "am", "start", "-W", "-n", package + "/.DisplayProbeActivity",
                      "--ez", "spcMotion", "true", timeout=25).decode()
        if "Status: ok" not in started.splitlines():
            raise AssertionError(f"Calibration fixture did not launch: {started}")
        console("start", "--size", "540x1200", "--time-limit", "10", str(video))
        try:
            time.sleep(1.5)
            adb("shell", "input", "touchscreen", "-d", "0", "tap", "270", "600")
            # No guest pixel reads while recording. Hold neither the fixture
            # nor the real app clock; this only retains an observed tail.
            time.sleep(1.0)
        finally:
            console("stop")
        frames = decode(video, root / "frames", expected_size=CAPTURE_SIZE)
        chosen = select(frames, 0)
        print("M07_MOTION_ENVIRONMENT_PASS " + ",".join(map(describe,chosen)), flush=True)
    except BaseException:
        # Diagnostic-only physical frames never count as app proof.
        if frames:
            diagnostics("calibration", frames)
        raise
    finally:
        adb("shell", "am", "force-stop", package)


def interrupted(*_):
    raise InterruptedError("Host swipe watcher stopped")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, interrupted)
    if sys.argv[1:] == ["calibrate"]:
        with tempfile.TemporaryDirectory(prefix="spc-motion-calibration-") as name:
            calibrate(Path(name))
    elif len(sys.argv) == 4 and sys.argv[1] == "watch":
        watch(Path(sys.argv[2]), Path(sys.argv[3]))
    else:
        raise SystemExit("usage: verify-swipe-motion.py calibrate | watch TRACE TEMP_DIR")
