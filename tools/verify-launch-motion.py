#!/usr/bin/env python3
"""Real cold launch on the disposable recovery emulator, with normal animation scale.

Only synthetic fixtures/Android launcher are recorded. No video or APK is
uploaded; publish five bounded full-frame visual proxies to the job log.
"""
from pathlib import Path
from dataclasses import dataclass
from io import BytesIO
from statistics import median
from PIL import Image, ImageChops, ImageDraw, ImageStat
import math
import os
import re
import xml.etree.ElementTree as ET
import subprocess
import sys
import tempfile
import time
from compact_visual_evidence import emit_compact

APP = "com.marios.swipephotocleaner"
SCALES = ("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
EXPECTED = ("SPLASH_EXIT_START", "SPLASH_EXIT_END", "HOME_ENTRANCE_START", "HOME_ENTRANCE_END")
FPS = 30
RECORD_LIMIT_SECONDS = 90
CAPTURE_SIZE = "540x1200"  # pinned display aspect; still above 360px classifier raster
HOME_XML = "/data/local/tmp/spc-launch-home.xml"


def adb(*args, timeout=20):
    return subprocess.run(["adb", *args], check=True, capture_output=True, timeout=timeout).stdout


def trace_events(trace, pid):
    pattern = re.compile(r"^\s*([0-9.]+)\s+" + re.escape(pid) +
                         r"\s+\d+\s+I\s+SPC_LAUNCH_MOTION\s*:\s+(\w+)\s*$")
    return [(float(m[1]), m[2]) for line in trace.splitlines() if (m := pattern.match(line))]


def sequence(trace, pid):
    events = trace_events(trace, pid)
    if tuple(name for _, name in events) != EXPECTED:
        raise AssertionError(f"Cold launch lacks one ordered native exit and Home entrance: {events}; trace={trace[-3000:]}")
    if not all(a[0] <= b[0] for a, b in zip(events, events[1:])):
        raise AssertionError(f"Non-monotonic launch timestamps: {events}")
    # User explicitly accepts a measured splash above two seconds. Keep
    # finite bounds and the real frame/endpoint checks independent of timing.
    # This is CI tolerance for the bounded remaining icon time + 300 ms exit.
    for a, b, low, high in ((0, 1, .10, 3.0), (2, 3, .25, 3.0)):
        duration = events[b][0] - events[a][0]
        if not low <= duration <= high:
            raise AssertionError(f"Unexpected visible animation interval {duration:.3f}s: {events}")
    return events



def brand_reservation(trace, pid, events):
    pattern = re.compile(r"^\s*([0-9.]+)\s+" + re.escape(pid) +
                         r"\s+\d+\s+I\s+SPC_LAUNCH_MOTION\s*:\s+BRAND_REMAINING_MS=(\d+)\s*$")
    matches = [(float(m[1]), int(m[2])) for line in trace.splitlines() if (m := pattern.match(line))]
    if len(matches) != 1:
        raise AssertionError(f"Expected one native branded reservation: {matches}")
    at, remaining = matches[0]
    if not (0 <= remaining <= 1700 and events[0][0] <= at <= events[1][0]
            and events[1][0]-at+.05 >= remaining/1000):
        raise AssertionError(f"Invalid or cut-short branded reservation: {matches}; trace={events}")
    print(f"LAUNCH_BRAND_RESERVATION_MS={remaining}", flush=True)
    return remaining


def is_launch_background(im):
    # The existing navy system launch background is intentionally distinct
    # from both organizer themes. Check multiple positions outside the logo.
    im = im.convert("RGB")
    w, h = im.size
    navy = (25, 37, 56)
    points = [(int(w*x), int(h*y)) for x in (.12, .25, .75, .88)
              for y in (.16, .30, .65, .82)]
    matched = sum(all(abs(a-b) <= 23 for a, b in zip(im.getpixel(p), navy)) for p in points)
    return matched >= 13


def is_splash(im):
    if not is_launch_background(im):
        return False
    im = im.convert("RGB")
    w, h = im.size
    icon = im.crop((w*3//8, h*2//5, w*5//8, h*3//5))
    bright = sum(1 for r,g,b in icon.getdata() if r > 165 and g > 165 and b > 165)
    return bright >= 8



def brand_fingerprint(im):
    """Measure colored card/arrow coverage relative to the invariant white photo.

    This is insensitive to uniform icon size/exit translation and uses the
    actual displayed pixels, not XML timing or synthetic interpolated frames.
    """
    im = im.convert("RGB")
    if not is_splash(im):
        return None
    w, h = im.size
    x0, y0 = w*3//8, h*2//5
    center = im.crop((x0, y0, w*5//8, h*3//5))
    white = [(x+x0, y+y0) for y in range(center.height) for x in range(center.width)
             if min(center.getpixel((x,y))) >= 177 and
             max(center.getpixel((x,y)))-min(center.getpixel((x,y))) <= 52]
    if not white:
        return None
    left, top = min(x for x,y in white), min(y for x,y in white)
    width = max(x for x,y in white)-left+1
    height = max(y for x,y in white)-top+1
    if width < 12 or height < 18 or not .42 <= width/height <= .85:
        return None
    cx, bottom = left+width/2, top+height
    # Arrow strokes are below the white card; measure side cards separately.
    # Broad relative color thresholds tolerate WebM chroma subsampling.
    def color_coverage(box, arrow=False):
        pixels = im.crop(tuple(round(v) for v in box)).getdata()
        red = sum(1 for r,g,b in pixels if r > (125 if arrow else 85) and r-g > 32 and r-b > 25)
        green = sum(1 for r,g,b in pixels if g > (125 if arrow else 70) and g-r > 33 and g-b > 12)
        return red/(width*height), green/(width*height)
    x1, x2 = cx-width*1.1, cx+width*1.1
    if not (0 <= x1 < x2 <= w and bottom+.34*height <= h):
        return None
    cards = color_coverage((x1, top, x2, bottom))
    arrows = color_coverage((x1, bottom+.025*height, x2, bottom+.34*height), arrow=True)
    return (*cards, *arrows)


def select_brand_frames(paths, first, last):
    """Demand actual ordered opening, partial arrows and completed arrows.

    Repeated final-logo frames or its exit scale/opacity alone cannot pass.
    Keep the existing five official launch/Home labels unchanged.
    """
    observed = []
    for i in range(first, last+1):
        with Image.open(paths[i]) as im:
            value = brand_fingerprint(im)
        if value is not None:
            observed.append((i, value))
    for end, final in reversed(observed):
        if min(final[2:]) < .018 or min(final[:2]) < .025:
            continue
        for start, early in observed:
            if start >= end or max(early[2:]) > .010:
                continue
            # Both colored cards visibly open from behind the white one.
            if min(final[k]-early[k] for k in (0,1)) < .012:
                continue
            middle = [(i, f) for i, f in observed if start < i < end and
                      max(f[2:]) >= .010 and
                      all(f[k] <= final[k]*.90 for k in (2,3)) and
                      min(final[k]-f[k] for k in (2,3)) >= .006]
            if middle:
                mid, partial = min(middle, key=lambda pair: abs(sum(pair[1][2:])-sum(final[2:])*.5))
                print(f"LAUNCH_BRAND_STAGES indices={start},{mid},{end} "
                      f"coverage={early},{partial},{final}", flush=True)
                return start, mid, end
    raise AssertionError(f"No genuine ordered card/arrow drawing phases: {observed[:80]}")


SYNTHETIC_HEADER_REGION = (.065, .119)

def header_fingerprint(path, region=SYNTHETIC_HEADER_REGION):
    with Image.open(path) as im:
        w, h = im.size
        # The settled Home toolbar is unchanged during its body entrance.
        # Exclude status bar and storage; never label a loading spinner Home.
        top, bottom = region
        return im.convert("RGB").crop((w*3//100, round(h*top), w*97//100, round(h*bottom))).resize(
            (180, 30), Image.Resampling.BILINEAR)


def same_home_header(path, reference, region=SYNTHETIC_HEADER_REGION):
    return difference(header_fingerprint(path, region), reference) <= 8


def body_fingerprint(path, region):
    with Image.open(path) as im:
        w, h = im.size
        top, bottom = region
        return im.convert("RGB").crop((0, round(h*top), w, round(h*bottom))).resize(
            (180, 90), Image.Resampling.BILINEAR)


def select_frames(paths, region, header_region=SYNTHETIC_HEADER_REGION):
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
    header = header_fingerprint(paths[end], header_region)
    if max(ImageStat.Stat(header).stddev) < 5:
        raise AssertionError("Settled Home toolbar not visibly present")
    # Storage is independently async and can change the whole-screen
    # distance in either direction. The intended entrance is the actual
    # non-storage Home groups: require progressively smaller distances on
    # that measured region, and two genuinely distinct rendered frames.
    # Do not let a changing storage card satisfy (or veto) this oracle.
    body_reference = body_fingerprint(paths[end], region)
    candidates = []
    first_home = None
    observations = []
    # Do not silently skip a Home flash before the final logo or a navy
    # return after a visible Home. #197 exposed exactly that reversal.
    for i in range(first+1, end):
        if first_home is not None and i-first_home > 3*FPS:
            break
        if same_home_header(paths[i], header, header_region):
            if first_home is None:
                first_home = i
            body = body_fingerprint(paths[i], region)
            delta = difference(body, body_reference)
            observations.append((i, round(delta, 3)))
            if delta >= .30:
                if delta >= 1 and any(value < .30 for _, value in observations[:-1]):
                    raise AssertionError(f"Home returned from settled to an intermediate phase at {i}; "
                                         "not progressively changing")
                candidates.append((i, delta, body))
        elif first_home is not None:
            with Image.open(paths[i]) as im:
                if is_launch_background(im):
                    raise AssertionError(f"Home returned to navy launch background at {i} after {first_home}; "
                                         "not progressively changing")
    if first_home is not None and first_home <= last:
        raise AssertionError("Native branded splash reappeared after Home; not progressively changing")
    # Preserve the non-storage visibility thresholds and require both
    # phases to be different from one another and the final settled state.
    # Resampled duplicated encoder frames cannot pass this test.
    pairs = [(early, mid) for early in candidates for mid in candidates
             if 1 <= mid[0]-early[0] <= 3*FPS and early[1] >= 1
             and early[1]-mid[1] >= .30
             and difference(early[2], mid[2]) >= .30]
    print(f"LAUNCH_HOME_PHASES region={region} splash={first},{last} "
          f"first_home={first_home} observed={observations}", flush=True)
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


def verify_endpoint(frame, native, label, check_toolbar=False, verbose=True,
                    header_region=SYNTHETIC_HEADER_REGION):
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
    if verbose:
        print(f"LAUNCH_ENDPOINT {label} {detail}", flush=True)
    if (max(abs(x) for x in bias) > ENDPOINT_MAX_CHANNEL_BIAS or
            mean_error > ENDPOINT_MAX_MEAN_ERROR or max(bands) > ENDPOINT_MAX_BAND_ERROR):
        raise AssertionError(f"Host recording {label} does not match observed display: {detail}")
    if check_toolbar:
        # Cross-capture toolbar comparison uses the same bounded bias and
        # low-pass resampling. The stricter unadjusted same-video header
        # check used to select early/mid phases remains unchanged.
        toolbar = correct_capture_bias(header_fingerprint(frame, header_region).resize(
            (60, 10), Image.Resampling.BILINEAR), bias)
        native_toolbar = header_fingerprint(native, header_region).resize((60, 10), Image.Resampling.BILINEAR)
        error = difference(toolbar, native_toolbar)
        if verbose:
            print(f"LAUNCH_ENDPOINT {label} toolbar_error={error:.2f} region={header_region} "
                  f"contrast={max(ImageStat.Stat(toolbar).stddev):.2f}/"
                  f"{max(ImageStat.Stat(native_toolbar).stddev):.2f}", flush=True)
        if (error > ENDPOINT_MAX_HEADER_ERROR or
                max(ImageStat.Stat(toolbar).stddev) < 5 or
                max(ImageStat.Stat(native_toolbar).stddev) < 5):
            raise AssertionError(f"Host recording {label} does not match actual Home toolbar")


def verify_recording_endpoints(frames, baseline, settled, lead_frames,
                               header_region=SYNTHETIC_HEADER_REGION):
    """Match independently observed native endpoints inside one recording.

    Launcher packages/dock can change during recorder initialization. Require
    a matching adjacent pair during the measured pre-launch lead-in, not an
    unrelated frame later in the clip. Home must still match the recording tail.
    """
    if len(frames) < 20:
        raise AssertionError("Cold-launch recording too short")
    before, after = fingerprint(baseline.path), fingerprint(settled.path)
    if difference(before, after) <= 8:
        raise AssertionError("Native baseline differs insufficiently from ready Home")
    if not 2 <= lead_frames < len(frames):
        raise AssertionError(f"Invalid pre-launch recording window: {lead_frames}/{len(frames)}")
    consecutive = 0
    matched_at = None
    last_error = "no launcher frames"
    for i, frame in enumerate(frames[:lead_frames]):
        with Image.open(frame) as im:
            if is_splash(im):
                break
        try:
            verify_endpoint(frame, baseline.path, "launcher", verbose=False)
        except AssertionError as error:
            consecutive = 0
            last_error = str(error)
        else:
            consecutive += 1
            if consecutive >= 2:
                matched_at = i
                break
    if matched_at is None:
        raise AssertionError(f"No consecutive native launcher matches in lead-in: {last_error}")
    verify_endpoint(frames[matched_at], baseline.path, "launcher")
    print(f"LAUNCH_BASELINE_MATCH frames={matched_at-1},{matched_at} lead_limit={lead_frames}", flush=True)
    verify_endpoint(frames[-1], settled.path, "settled Home", check_toolbar=True,
                    header_region=header_region)


def home_signature(raw):
    """A fresh app-owned native Home tree with completed storage values."""
    try:
        root = ET.fromstring(raw)
    except ET.ParseError:
        return None
    app_nodes = [n for n in root.iter("node") if n.get("package") == APP]
    def unique(field, value):
        matches = [n for n in app_nodes if n.get(field) == value]
        return matches[0] if len(matches) == 1 else None
    def bounds(n):
        match = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if match:
            a,b,c,d = map(int, match.groups())
            if a<c and b<d:
                return a,b,c,d
        return None
    tags = ("storageUsage", "storageDiskFree", "storageDiskUsed", "storagePhotoLine", "storageVideoLine")
    nodes = [unique("resource-id", t) for t in tags] + [
        unique("text", "SwipePhotoCleaner"), unique("text", "Folder sorting"),
        unique("text", "Choose one or two destination folders to start sorting.")]
    if any(n is None for n in nodes):
        return None
    rects = tuple(bounds(n) for n in nodes)
    if any(r is None for r in rects):
        return None
    texts = tuple(n.get("text", "") for n in nodes)
    if not (texts[1].endswith(" free") and " used of " in texts[2] and
            re.fullmatch(r"Photos: [0-9]+ · .+", texts[3]) and
            re.fullmatch(r"Videos: [0-9]+ · .+", texts[4]) and
            not any("selected only" in t or "unknown" in t for t in texts[3:5])):
        return None
    card = rects[0]
    if not all(card[0] <= x < z <= card[2] and card[1] <= y < w <= card[3]
               for x,y,z,w in rects[1:5]):
        return None
    if not (card[3] < rects[6][1] < rects[7][1]):
        return None
    return texts, rects


@dataclass(frozen=True)
class LaunchDisk:
    at: float
    total: int
    available: int
    free_label: str
    used_label: str


def latest_launch_disk(trace, pid):
    """Select the last actual same-process StatFs observation, fail closed on malformed data."""
    prefix = re.compile(r"^\s*([0-9]+(?:\.[0-9]+)?)\s+" + re.escape(pid) +
                        r"\s+\d+\s+I\s+SPC_LAUNCH_DISK\s*:\s*(.*)$")
    rows = [m for line in trace.splitlines() if (m := prefix.fullmatch(line))]
    if not rows:
        return None
    row = rows[-1]
    values = re.fullmatch(r"total=(\d+) available=(\d+) free=\[([^\[\]]+)\] used=\[([^\[\]]+)\]", row[2])
    if values is None:
        return None
    total, available = int(values[1]), int(values[2])
    at = float(row[1])
    if not 0 <= available <= total or total <= 0 or at <= 0:
        return None
    return LaunchDisk(at, total, available, values[3], values[4])


def read_launch_disk(pid):
    trace = adb("logcat", "-d", "-v", "epoch", "--pid=" + pid,
                "-s", "SPC_LAUNCH_DISK:I", "*:S", timeout=5).decode()
    disk = latest_launch_disk(trace, pid)
    print(f"LAUNCH_DISK_SOURCE pid={pid} {disk!r}", flush=True)
    return disk


def same_ready_home(recorded, endpoint, recorded_disk=None, endpoint_disk=None):
    """Keep exact Home identity; changed disk labels need actual same-PID source evidence.

    Disk readings are live, not a Home identity token. Do not widen a numeric
    tolerance to match a failed run: require the actual two StatFs snapshots,
    matching Android-formatted labels, unchanged raw capacity and coherent
    complementary usage. Exact geometry, media, stability and pixel gates remain.
    """
    if recorded == endpoint:
        return True
    old_texts, old_bounds = recorded
    new_texts, new_bounds = endpoint
    if (len(old_texts) != 8 or len(new_texts) != 8 or old_bounds != new_bounds
            or old_texts[:1] != new_texts[:1] or old_texts[3:] != new_texts[3:]):
        return False

    def disk_tenths(texts):
        free = re.fullmatch(r"(\d+)\.(\d) GB free", texts[1])
        used = re.fullmatch(r"(\d+)\.(\d) GB used of (\d+)\.(\d) GB", texts[2])
        if free is None or used is None:
            return None
        values = (10 * int(free[1]) + int(free[2]),
                  10 * int(used[1]) + int(used[2]),
                  10 * int(used[3]) + int(used[4]))
        if abs(values[0] + values[1] - values[2]) > 1:
            return None
        return values

    before, after = disk_tenths(old_texts), disk_tenths(new_texts)
    if before is None or after is None or before[2] != after[2]:
        return False
    if (recorded_disk is None or endpoint_disk is None
            or recorded_disk.total != endpoint_disk.total
            or recorded_disk.at >= endpoint_disk.at
            or (recorded_disk.free_label, recorded_disk.used_label) != old_texts[1:3]
            or (endpoint_disk.free_label, endpoint_disk.used_label) != new_texts[1:3]):
        return False
    raw_delta = endpoint_disk.available - recorded_disk.available
    free_delta, used_delta = after[0] - before[0], after[1] - before[1]
    # The Android formatter uses decimal GB on this pinned API. Each
    # rounded delta can differ from its source delta by at most one 0.1 GB
    # display unit (the two endpoints' independent rounding errors).
    unit = 100_000_000
    return (raw_delta != 0 and free_delta * raw_delta >= 0
            and used_delta * raw_delta <= 0 and free_delta * used_delta <= 0
            and abs(free_delta * unit - raw_delta) <= unit
            and abs(used_delta * unit + raw_delta) <= unit)


def measure_header_region(rects, width, height):
    """Use the independently observed title, not a fixed physical y band.

    #208's native title is below the old 6.5–11.9% screen crop; that
    crop compared nearly blank status/background despite real matching Home.
    Require the real title bounds strictly above the storage card; include
    the adjacent toolbar icons and a small bounded padding around the title.
    """
    x, top, right, bottom = rects[5]
    storage_top = rects[0][1]
    if not (0 <= x < right <= width and 0 < top < bottom <= storage_top <= height):
        raise AssertionError(f"Native title does not precede storage: {rects[5]}, {rects[0]}")
    pad = (bottom-top)/4
    return max(0, top-pad)/height, min(storage_top, bottom+pad)/height


def observe_home_signature():
    # The dump is a fresh observation, not an earlier cached file. Never
    # match splash/loading/access-denied states or retry a launch.
    adb("shell", "rm", "-f", HOME_XML)
    result = adb("shell", "uiautomator", "dump", HOME_XML, timeout=12).decode(errors="replace")
    if "ERROR: could not get idle state" in result or "ERROR: null root node" in result:
        return None  # bounded fresh observation only; never retry the launch
    return home_signature(adb("exec-out", "cat", HOME_XML, timeout=5))


def observe_home(path):
    signature = observe_home_signature()
    return (native_capture(path), signature) if signature is not None else (None, None)


def wait_stable_home_signature(pid, seconds=25):
    """Observe four stable Home trees corroborated by the actual disk source."""
    deadline = time.monotonic() + seconds
    previous = None
    consecutive = 0
    while (observed_at := time.monotonic()) < deadline:
        signature = observe_home_signature()
        disk = read_launch_disk(pid) if signature is not None else None
        # A stale but repeatedly identical accessibility tree is not settled
        # when the actual same-process StatFs labels already differ (#257).
        if (signature is not None and
                (disk is None or (disk.free_label, disk.used_label) != signature[0][1:3])):
            print(f"LAUNCH_HOME_DISK_OBSERVATION_INCOHERENT signature={signature!r} source={disk!r}", flush=True)
            signature = None
        completed_at = time.monotonic()
        if completed_at > deadline:
            break
        if signature != previous:
            print(f"LAUNCH_HOME_SEMANTIC_CHANGE {signature!r}", flush=True)
        consecutive = consecutive + 1 if signature is not None and signature == previous else int(signature is not None)
        if consecutive >= 4:
            print(f"LAUNCH_HOME_RECORDED_STABLE {signature!r}", flush=True)
            return signature, disk
        previous = signature
        # Fresh UI dumps can themselves take several seconds. Keep the
        # minimum start-to-start polling interval without adding idle time
        # after an already slow observation. Four coherent trees, the
        # original 25s deadline and all physical-motion gates are unchanged.
        delay = .65 - (completed_at - observed_at)
        if delay > 0:
            time.sleep(delay)
    raise AssertionError("Native Home did not reach four consecutive source-coherent semantic observations during recording")


def wait_stable_native(root, label, observe, seconds):
    """Wait for two consecutive coherent observations, not an assertion retry."""
    deadline = time.monotonic() + seconds
    previous = None
    for i in range(100):
        if time.monotonic() >= deadline:
            break
        sample, identity = observe(root / f"native-{label}-{i}.png")
        if time.monotonic() > deadline:
            break
        if sample is not None:
            if previous is not None:
                prior, signature = previous
                # Exclude system clock/bars; detect dock, content, alpha and geometry
                # changes while preserving identical semantic identity.
                with Image.open(sample.path) as a, Image.open(prior.path) as b:
                    same_size = a.size == b.size
                if (same_size and identity == signature and
                        sample.start >= prior.end and sample.at-prior.at >= .5 and
                        difference(fingerprint(sample.path), fingerprint(prior.path)) <= 1.5):
                    print(f"LAUNCH_NATIVE_STABLE {label} samples={i+1} duration={sample.at-prior.at:.2f}s", flush=True)
                    return sample, identity
            previous = sample, identity
        else:
            previous = None
        time.sleep(.65)
    raise AssertionError(f"Native {label} did not reach a stable observed state")


def console(*args):
    # adb emu may itself exit zero on a console KO; require the acknowledged
    # command, not just the subprocess status.
    output = adb("emu", "screenrecord", *args).decode().strip()
    if not output.splitlines() or output.splitlines()[-1].strip() != "OK" or "KO:" in output:
        raise AssertionError(f"Emulator screenrecord {args[0]} not acknowledged: {output}")
    print(f"HOST_SCREENRECORD {args[0]} {output}", flush=True)


def record_launch(video, samples, recorder_clean=None):
    """One real launch; independently observed endpoints outside the encoder."""
    # #207 failed before launching the app because a simultaneous guest
    # screencap timed out. No pixel readback may overlap host recording.
    # Require the recorded lead-in and tail to match the separately observed
    # native launcher and ready Home; no substitute frames or launch retry.
    if recorder_clean is None:
        recorder_clean = [True]
    baseline, _ = wait_stable_native(video.parent, "launcher",
        lambda path: (native_capture(path), "launcher"), seconds=15)
    samples.append(baseline)
    started = time.monotonic()
    # A missing start/stop ACK makes ownership unknown, not clean.
    recorder_clean[0] = False
    console("start", "--size", CAPTURE_SIZE, "--time-limit", str(RECORD_LIMIT_SECONDS), str(video))
    try:
        time.sleep(1.5)  # genuine pre-launch recorder lead-in, not an app delay
        lead_frames = math.ceil((time.monotonic()-started)*FPS) + FPS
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
            if (any(name == "HOME_ENTRANCE_END" for _, name in trace_events(trace, pid)) or
                    time.monotonic() >= deadline):
                events = sequence(trace, pid)
                break
            time.sleep(.20)
        print("LAUNCH_MOTION_TRACE", events, flush=True)
        brand_reservation(trace, pid, events)
        # Observe real completed storage values and unchanged geometry without
        # asking SurfaceFlinger for screenshots during the encoder session.
        recorded_signature, recorded_disk = wait_stable_home_signature(pid)
        if adb("shell", "pidof", APP).decode().strip() != pid:
            raise AssertionError("Organizer process changed during the observed launch")
        time.sleep(.75)  # capture settled storage value animation, no UI hold
        if time.monotonic()-started >= RECORD_LIMIT_SECONDS-2:
            raise AssertionError("Host recording may have hit its automatic time limit")
    except BaseException:
        try:
            console("stop")
            recorder_clean[0] = True
        except Exception as stop_error:
            print(f"HOST_SCREENRECORD_CLEANUP_FAILED: {stop_error}", flush=True)
        raise
    else:
        console("stop")
        recorder_clean[0] = True
    # Pixel endpoint is independently checked only after the recorder is
    # stopped; ready Home identity and same PID must still match the observed
    # in-recording state. A changed live disk reading needs exact raw StatFs
    # source evidence; verify_recording_endpoints still checks all tail pixel bands.
    # Read the bounded same-PID debug window-state trace only after the
    # encoder has stopped. No concurrent pixel readback, extra launch, or
    # clock correction. Request flags are not physical glyph evidence.
    try:
        bar_trace = adb("logcat", "-d", "-v", "epoch", "--pid=" + pid,
                        "-s", "SPC_LAUNCH_BARS:I", "*:S", timeout=5).decode()
        bar_lines = [line for line in bar_trace.splitlines() if "SPC_LAUNCH_BARS" in line]
        if bar_lines:
            print("LAUNCH_BAR_REQUEST_TRACE_BEGIN", flush=True)
            for line in bar_lines:
                print(line, flush=True)
            print("LAUNCH_BAR_REQUEST_TRACE_END", flush=True)
        else:
            print("LAUNCH_BAR_REQUEST_TRACE_UNAVAILABLE", flush=True)
    except Exception as error:
        print(f"LAUNCH_BAR_REQUEST_TRACE_UNAVAILABLE: {error}", flush=True)
    settled, signature = wait_stable_native(video.parent, "home", observe_home, seconds=25)
    samples.append(settled)
    endpoint_pid = adb("shell", "pidof", APP).decode().strip()
    print(f"LAUNCH_HOME_ENDPOINT signature={signature!r} pid={endpoint_pid}", flush=True)
    endpoint_disk = read_launch_disk(pid)
    if (endpoint_pid != pid or not same_ready_home(recorded_signature, signature,
                                                   recorded_disk, endpoint_disk)):
        raise AssertionError(f"Recorded Home identity changed before independent endpoint capture: "
                             f"recorded={recorded_signature!r}, endpoint={signature!r}, pid={pid}/{endpoint_pid}")
    if baseline.end > events[0][0] or settled.start < events[-1][0]:
        raise AssertionError("Native endpoint timestamps do not bracket actual launch motion")
    with Image.open(settled.path) as im:
        rects = signature[1]
        if not all(0 <= x < z <= im.width and 0 <= y < w <= im.height for x,y,z,w in rects):
            raise AssertionError("Native Home bounds fall outside the observed physical display")
        # Preserve the original 16px padding in logical coordinates now that
        # this motion-only AVD has half the original physical density.
        region = (rects[0][3]/im.height, min(1.0, (rects[7][3]+im.height/150)/im.height))
        header_region = measure_header_region(rects, im.width, im.height)
    if not 0 < region[0] < region[1] <= 1:
        raise AssertionError(f"Invalid native non-storage entrance region: {region}")
    return pid, events, lead_frames, region, header_region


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


def emit_failure_diagnostics(frames, samples, events, header_region=None):
    # Cover the full recording, not only its first seconds.
    if frames:
        indices = sorted(set(round((len(frames)-1)*i/11) for i in range(12)))
        for group, start in enumerate((0, 6)):
            diagnostic_sheet(f"SPC_LAUNCH_DIAG_VIDEO_{group}", [
                (f"video {i}/{FPS}s", frames[i]) for i in indices[start:start+6]])
        # Uniformly spaced overviews can completely miss a 510 ms
        # entrance in a 30s recording. On failure report dense real
        # transition frames as well, never with official phase labels.
        try:
            splash_indices = []
            for i, frame in enumerate(frames):
                with Image.open(frame) as im:
                    if is_splash(im):
                        splash_indices.append(i)
            if splash_indices:
                # #209: the first detected logo already had partially drawn
                # arrows. Preserve the actual physical lead-in and first
                # visible logo frames, not only the later Home transition.
                first = splash_indices[0]
                opening = list(range(max(0, first-4), min(len(frames), first+18), 2))
                for group, start in enumerate(range(0, len(opening), 6)):
                    diagnostic_sheet(f"SPC_LAUNCH_DIAG_OPENING_{group}", [
                        (f"video {i}/{FPS}s", frames[i]) for i in opening[start:start+6]])
            if splash_indices and header_region is not None:
                header = header_fingerprint(frames[-1], header_region)
                first_home = next((i for i in range(splash_indices[-1]+1, len(frames))
                                   if same_home_header(frames[i], header, header_region)), None)
                if first_home is not None:
                    # At most two bounded windows: first matching header
                    # and the first reappearance after it was lost.
                    lost = next((i for i in range(first_home+1, min(len(frames), first_home+3*FPS))
                                 if not same_home_header(frames[i], header, header_region)), None)
                    returned = next((i for i in range(lost+1, min(len(frames), first_home+6*FPS))
                                     if same_home_header(frames[i], header, header_region)), None) if lost is not None else None
                    nearby = sorted(set(i for center in (first_home, returned) if center is not None
                                        for i in range(max(0, center-4), min(len(frames), center+FPS), 2)))
                    for group, start in enumerate(range(0, len(nearby), 6)):
                        diagnostic_sheet(f"SPC_LAUNCH_DIAG_TRANSITION_{group}", [
                            (f"video {i}/{FPS}s", frames[i]) for i in nearby[start:start+6]])
        except Exception as error:
            print(f"LAUNCH_TRANSITION_DIAGNOSTICS_FAILED: {error}", flush=True)
    if samples:
        origin = events[0][0] if events else samples[0].at
        diagnostic_sheet("SPC_LAUNCH_DIAG_NATIVE_0",
                         [(f"exit {s.at-origin:+.2f}s", s.path) for s in samples])


def decoded_paths(root):
    return sorted(root.glob("frame-*.png"), key=lambda p: int(p.stem.split("-")[-1]))


def decode_frames(video, root, *, expected_size=None):
    if decoded_paths(root):
        raise AssertionError("Decode destination is not empty")
    if expected_size is not None:
        actual = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0",
            "-show_entries", "stream=width,height", "-of", "csv=p=0:s=x", str(video)],
            capture_output=True, check=True, timeout=15).stdout.decode().strip()
        if actual != expected_size:
            raise AssertionError(f"Unexpected physical recorder size: {actual}, expected {expected_size}")
        print(f"LAUNCH_HOST_RECORDING_SIZE={actual}", flush=True)
    subprocess.run(["ffmpeg", "-nostdin", "-n", "-hide_banner", "-loglevel", "error", "-i", str(video),
                    "-vf", f"fps={FPS},scale=360:-1", "-frames:v", str(RECORD_LIMIT_SECONDS*FPS+1),
                    str(root / "frame-%03d.png")], check=True, timeout=60)
    paths = decoded_paths(root)
    if not paths or len(paths) > RECORD_LIMIT_SECONDS*FPS or any(
            int(p.stem.split("-")[-1]) != i for i,p in enumerate(paths, start=1)):
        raise AssertionError(f"Missing, noncontiguous or over-limit decoded frames: {len(paths)}")
    return paths


def navigation_row(im, y):
    """Measure the rendered gesture-handle core against both adjacent flanks."""
    def lum(rgb):
        def linear(v):
            v /= 255
            return v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4
        return sum(k * linear(v) for k, v in zip((.2126, .7152, .0722), rgb))
    w = im.width
    def level(a, b):
        return median(lum(im.getpixel((x, y))) for x in range(round(a*w), round(b*w)))
    def contrast(a, b):
        return (max(a, b) + .05) / (min(a, b) + .05)
    flanks = (level(.22, .30), level(.70, .78))
    core = (level(.42, .47), level(.475, .525), level(.53, .58))
    if contrast(*flanks) > 1.12 or contrast(min(core), max(core)) > 1.12:
        return None
    if min(core) > max(flanks):
        polarity = "light"
    elif max(core) < min(flanks):
        polarity = "dark"
    else:
        # A disappearing or nearly invisible handle is not good contrast.
        if contrast(min(core + flanks), max(core + flanks)) > 1.12:
            return None
        polarity = "indeterminate"
    return min(contrast(a, b) for a in core for b in flanks), polarity


def navigation_reference_row(im):
    """Locate a single coherent stroke in the actual settled bottom strip."""
    runs = []
    for y in range(1, im.height - 1):
        value = navigation_row(im, y)
        if value is not None and value[0] >= 3 and value[1] != "indeterminate":
            if runs and runs[-1][-1] == y - 1:
                runs[-1].append(y)
            else:
                runs.append([y])
    # The pinned 540px gesture display has a thin horizontal handle, not a
    # large panel or two competing strokes. Unknown geometry stays unknown.
    candidates = [r for r in runs if 2 <= len(r) <= 12]
    if len(runs) != 1 or len(candidates) != 1:
        return None
    rows = candidates[0]
    return rows[len(rows)//2]


def decode_navigation_strips(video, chosen):
    """Read the same 30fps host recording at native 540px width, no WebP."""
    _, last_splash, early, mid, settled = chosen
    end = min(settled, early + 3*FPS)
    if not 0 <= last_splash < early <= mid <= end <= settled or end-last_splash > 6*FPS:
        raise AssertionError(f"Unbounded navigation observation: {chosen}")
    indices = list(range(last_splash, end+1))
    if settled > end:
        indices.append(settled)
    width, height = map(int, CAPTURE_SIZE.split("x"))
    strip = 72
    select = f"between(n\\,{last_splash}\\,{end})+eq(n\\,{settled})"
    raw = subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-i", str(video),
        "-vf", f"fps={FPS},select={select},crop={width}:{strip}:0:{height-strip}",
        "-fps_mode", "passthrough", "-frames:v", str(len(indices)+1),
        "-f", "rawvideo", "-pix_fmt", "rgb24", "-"],
        check=True, capture_output=True, timeout=60).stdout
    stride = width*strip*3
    if len(raw) != stride*len(indices):
        raise AssertionError(f"Navigation crop frame count mismatch: {len(raw)} bytes for {len(indices)} frames")
    return {i: Image.frombytes("RGB", (width, strip), raw[n*stride:(n+1)*stride])
            for n, i in enumerate(indices)}


def summarize_navigation_contrast(strips, native):
    """Use a fixed core row calibrated to two independent settled captures."""
    settled = strips[max(strips)]
    if native.size != (settled.width, int(CAPTURE_SIZE.split("x")[1])):
        raise AssertionError(f"Unexpected native navigation reference size: {native.size}")
    native = native.convert("RGB").crop((0, native.height-settled.height, native.width, native.height))
    native_y, video_y = navigation_reference_row(native), navigation_reference_row(settled)
    if native_y is None or video_y is None or abs(native_y-video_y) > 2:
        raise AssertionError(f"Navigation reference geometry not corroborated: {native_y}, {video_y}")
    native_value, video_value = navigation_row(native, native_y), navigation_row(settled, video_y)
    if native_value[1] != video_value[1]:
        raise AssertionError(f"Navigation reference polarity mismatch: {native_value}, {video_value}")
    observations = {i: navigation_row(im, video_y) for i, im in strips.items()}
    return native_value, video_value, video_y, observations


def report_navigation_contrast(video, chosen, native):
    # Diagnostic only, after recording has stopped. No change to motion
    # acceptance or to app behavior; missing evidence cannot close V237-01.
    try:
        strips = decode_navigation_strips(video, chosen)
        with Image.open(native) as im:
            reference, settled, row, values = summarize_navigation_contrast(strips, im)
        known = [(i, v[0]) for i, v in values.items() if v is not None]
        unknown = [i for i, v in values.items() if v is None]
        low = [i for i, ratio in known if ratio < 3]
        below_text_target = [i for i, ratio in known if ratio < 4.5]
        worst = min(known, key=lambda x: x[1])
        status = "INCONCLUSIVE" if unknown else "LOW" if low else "OBSERVED_GE3"
        # Include actual background and handle color samples at the worst
        # frame and selected endpoints to distinguish premature backing
        # removal from a polarity blend or other compositor behavior.
        def sample_rgb(i):
            im = strips[i]
            return tuple(tuple(round(median(im.getpixel((x, row))[c]
                for x in range(round(a*im.width), round(b*im.width)))) for c in range(3))
                for a, b in ((.22, .30), (.475, .525), (.70, .78)))
        print(f"LAUNCH_NAV_CONTRAST status={status} native={reference} video_settled={settled} "
              f"row={row} frames={len(values)} worst={worst} below3={low} "
              f"below4_5={below_text_target} unknown={unknown} "
              f"selected={[(i, values[i]) for i in chosen[1:]]} "
              f"rgb_left_core_right={[(i, sample_rgb(i)) for i in dict.fromkeys([*chosen[1:], worst[0]])]}", flush=True)
    except (AssertionError, OSError, subprocess.SubprocessError, ValueError) as error:
        print(f"LAUNCH_NAV_CONTRAST status=INCONCLUSIVE reason={error}", flush=True)


def synthetic_brand_frame(phase):
    """Host-oracle fixture only; not a real Android render."""
    im = Image.new("RGB", (360, 800), "#192538")
    d = ImageDraw.Draw(im)
    if phase > 0:
        d.rounded_rectangle((131, 357, 181, 442), 7, fill="#8B4B56", outline="#F18B89", width=2)
        d.rounded_rectangle((179, 357, 229, 442), 7, fill="#276B59", outline="#76E1B4", width=2)
    d.rounded_rectangle((151, 350, 209, 445), 8, fill="#344766", outline="#F7FAFF", width=4)
    if phase == 1:
        d.line((167, 458, 153, 458), fill="#F18B89", width=5)
        d.line((193, 458, 207, 458), fill="#76E1B4", width=5)
    elif phase == 2:
        d.line((167, 458, 131, 458, 140, 450), fill="#F18B89", width=5)
        d.line((131, 458, 140, 466), fill="#F18B89", width=5)
        d.line((193, 458, 229, 458, 220, 450), fill="#76E1B4", width=5)
        d.line((229, 458, 220, 466), fill="#76E1B4", width=5)
    return im


def verify_synthetic_recording(root):
    """Codec + endpoint + phase selection in one chained synthetic regression."""
    source = root / "source"
    source.mkdir()
    def launcher(stable):
        im = Image.new("RGB", (360, 800), "#695d4e")
        draw = ImageDraw.Draw(im)
        for x in range(30, 331, 60):
            y = 680 if stable else 555
            draw.rectangle((x, y, x+30, y+30), fill="#eeeeee")
        draw.rectangle((15, 735, 345, 755), fill="#eeeeee")
        return im
    loading = Image.new("RGB", (360, 800), "#eeeeee")
    ImageDraw.Draw(loading).rectangle((150, 390, 210, 405), fill="#8066bb")
    def home(alpha, ready, storage_drift=False):
        im = Image.new("RGB", (360, 800), "#eeeeee")
        d = ImageDraw.Draw(im)
        d.rectangle((15, 108, 208, 124), fill="#17181a")
        d.rounded_rectangle((15, 139, 345, 240), 7, fill="#ffffff")
        d.rectangle((25, 150, 320, 175), fill="#b0b0b0" if ready else "#303030" if storage_drift else "#d7d7d7")
        shade = tuple(round(238*(1-alpha)+v*alpha) for v in (80, 65, 110))
        d.rectangle((15, 265, 345, 295), fill=shade)
        d.rectangle((15, 315, 180, 328), fill=shade)
        d.rectangle((15, 345, 300, 360), fill=shade)
        return im
    before, after = root / "baseline.png", root / "settled.png"
    launcher(True).save(before)
    home(1, True).save(after)
    stages = ((launcher(False), 6), (launcher(True), 10), (synthetic_brand_frame(0), 4), (synthetic_brand_frame(1), 4), (synthetic_brand_frame(2), 4), (loading, 8),
              (home(.15, False), 6), (home(.6, False, storage_drift=True), 6), (home(1, False), 10),
              (home(1, True), 12))
    count = 0
    for im, repetitions in stages:
        for _ in range(repetitions):
            count += 1
            im.save(source / f"source-{count:03d}.png")
    video = root / "launch.webm"
    subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
                    "-framerate", str(FPS), "-i", str(source / "source-%03d.png"),
                    "-vf", "scale=540:1200", "-c:v", "libvpx", "-threads", "2", "-pix_fmt", "yuv420p", str(video)],
                   check=True, timeout=30)
    frames = decode_frames(video, root, expected_size=CAPTURE_SIZE)
    if len(frames) != count:
        raise AssertionError(f"Synthetic launch frame count {len(frames)} != {count}")
    baseline = NativeSample(1, 1.1, before)
    settled = NativeSample(5, 5.1, after)
    rects = ((15, 139, 345, 240),)*5 + ((15, 102, 210, 130),)
    header_region = measure_header_region(rects, 360, 800)
    verify_recording_endpoints(frames, baseline, settled, lead_frames=16, header_region=header_region)
    chosen = select_frames(frames, (.30, .48), header_region)
    if not (16 <= chosen[0] <= chosen[1] < 28 and
            36 <= chosen[2] < chosen[3] < 48 and chosen[4] == count-1):
        raise AssertionError(f"Incorrect phases in synthetic launch: {chosen}")
    brand_indices = select_brand_frames(frames, chosen[0], chosen[1])
    if not (16 <= brand_indices[0] < 20 <= brand_indices[1] < 24 <= brand_indices[2] < 28):
        raise AssertionError(f"Incorrect branded fixture phases: {brand_indices}")
    print(f"LAUNCH_CHAIN_PREFLIGHT_PASS frames={count} indices={chosen} brand={brand_indices}", flush=True)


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
            frames = decode_frames(video, root, expected_size=CAPTURE_SIZE)
            if len(frames) != 2*FPS:
                raise AssertionError(f"Expected {2*FPS} decoded {FPS}fps frames, found {len(frames)}")
            for frame in (frames[0], frames[-1]):
                with Image.open(frame) as im:
                    if im.size != (360, 800):
                        raise AssertionError(f"Unexpected decoded frame size: {im.size}")
                    im.load()
            print(f"LAUNCH_FFMPEG_PREFLIGHT_PASS codec={codec} frames={len(frames)} size=360x800", flush=True)
        chained = Path(name) / "chain"
        chained.mkdir()
        verify_synthetic_recording(chained)


def run():
    recorder_clean = [True]
    cleanup_path = os.environ.get("SPC_LAUNCH_RECORDER_CLEAN")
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
            samples, events, frames = [], [], []
            header_region = None
            try:
                pid, events, lead_frames, region, header_region = record_launch(video, samples, recorder_clean)
                if not video.is_file() or video.stat().st_size == 0:
                    raise AssertionError("Host screenrecord did not produce its fresh WebM")
                frames = decode_frames(video, root, expected_size=CAPTURE_SIZE)
                verify_recording_endpoints(frames, *samples, lead_frames, header_region)
                chosen = select_frames(frames, region, header_region)
                brand_indices = select_brand_frames(frames, chosen[0], chosen[1])
                print(f"LAUNCH_FRAME_SOURCE=host-physical-display indices={chosen}", flush=True)
                for name, i in zip(("OPENING", "ARROWS_PARTIAL", "COMPLETE"), brand_indices):
                    emit_compact("SPC_LAUNCH_BRAND_" + name, frames[i].read_bytes(), focused=True)
                labels = ("SPLASH_FIRST", "SPLASH_LAST", "HOME_EARLY", "HOME_MID", "HOME_SETTLED")
                for label, i in zip(labels, chosen):
                    emit_compact("M06_LAUNCH_" + label, frames[i].read_bytes(), focused=True)
                report_navigation_contrast(video, chosen, samples[-1].path)
                print(f"LAUNCH_MOTION_CAPTURED frames={len(frames)} pid={pid} visual_review=REQUIRED", flush=True)
            except Exception:
                # Best effort diagnostics only. A recorder failure or missing
                # phase must remain fatal, even if a screenshot looks right.
                try:
                    if not recorder_clean[0]:
                        raise AssertionError("Recorder ownership unknown; suppress competing pixel readback")
                    if not frames:
                        # If decoding failed partway, preserve only partial diagnostic
                        # frames; never overwrite/retry them as passing evidence.
                        frames = decoded_paths(root)
                        if not frames and video.is_file() and video.stat().st_size:
                            frames = decode_frames(video, root)
                    if len(samples) < 2:
                        samples.append(native_capture(root / "native-after-failure.png"))
                    emit_failure_diagnostics(frames, samples, events, header_region)
                except Exception as diagnostic_error:
                    print(f"LAUNCH_DIAGNOSTICS_FAILED: {diagnostic_error}", flush=True)
                raise
    finally:
        try:
            adb("shell", "rm", "-f", HOME_XML)
        finally:
            for key, value in old.items():
                if value == "null":
                    adb("shell", "settings", "delete", "global", key)
                else:
                    adb("shell", "settings", "put", "global", key, value)
        if cleanup_path and recorder_clean[0]:
            Path(cleanup_path).touch()


if __name__ == "__main__":
    if sys.argv[1:] == ["--verify-ffmpeg"]:
        verify_ffmpeg()
    elif not sys.argv[1:]:
        run()
    else:
        raise SystemExit("usage: verify-launch-motion.py [--verify-ffmpeg]")
