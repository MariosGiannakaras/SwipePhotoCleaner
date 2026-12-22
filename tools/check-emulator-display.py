#!/usr/bin/env python3
"""Fail closed on a broken disposable emulator display/input before native testing.

The independently installed synthetic fixture contains no organizer code and
performs no media or permission mutations. A real screen capture and one actual
shell touch must show two distinct expected content colors, not just system bars.
"""
import argparse
from io import BytesIO
import subprocess
import re
import time
import xml.etree.ElementTree as ET

from PIL import Image
from compact_visual_evidence import emit_compact, MAX_COMPACT_SOURCE_BYTES, MAX_SOURCE_PIXELS

PACKAGE = "com.marios.swipephotocleaner.m06fixture"
COMPONENT = PACKAGE + "/.DisplayProbeActivity"
BEFORE = (181, 27, 40)
AFTER = (25, 118, 59)


def adb(*args, timeout=15):
    return subprocess.run(["adb", *args], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                          timeout=timeout, check=True).stdout


def capture():
    raw = adb("exec-out", "screencap", "-p")
    if len(raw) > MAX_COMPACT_SOURCE_BYTES:
        raise ValueError("Oversize emulator display capture")
    with Image.open(BytesIO(raw)) as frame:
        if frame.format != "PNG" or frame.width * frame.height > MAX_SOURCE_PIXELS:
            raise ValueError("Invalid emulator display capture")
        image = frame.convert("RGB")
    return raw, image


def content_matches(image, expected):
    # Sample the interior on a 3x3 grid: black content with normal SystemUI
    # bars, a stale frame, a colored overlay or a mismatched surface must fail.
    if image.width < 100 or image.height < 100:
        return False
    return all(all(abs(actual - wanted) <= 3 for actual, wanted in zip(
        image.getpixel((image.width * x // 4, image.height * y // 4)), expected))
        for x in (1, 2, 3) for y in (1, 2, 3))


def wait_for_content(expected, phase, seconds=20):
    deadline = time.monotonic() + seconds
    while True:
        _, image = capture()
        if content_matches(image, expected):
            print(f"M07_DISPLAY_{phase}=PASS size={image.width}x{image.height} color={expected}", flush=True)
            return image.size
        if time.monotonic() >= deadline:
            raise RuntimeError(f"{phase}: wrong rendered content; center={image.getpixel((image.width//2, image.height//2))}; expected={expected}")
        # Observe asynchronous rendering, never retry the input itself.
        time.sleep(0.5)


def focused_window_entry(dump, pattern):
    """Return the actual focused dispatcher entry on display 0."""
    if not re.search(r"(?m)^\s*DispatchEnabled:\s*true\s*$", dump):
        return None
    if not re.search(r"(?m)^\s*DispatchFrozen:\s*false\s*$", dump):
        return None
    lines = dump.splitlines()
    for i, line in enumerate(lines):
        if line.strip() != "FocusedWindows:":
            continue
        indentation = len(line) - len(line.lstrip())
        for entry in lines[i + 1:]:
            if not entry.strip():
                continue
            if len(entry) - len(entry.lstrip()) <= indentation:
                break
            if re.search(r"\bdisplayId\s*=\s*0\b", entry) and re.search(pattern, entry):
                return entry.strip()
    return None


def focused_probe_entry(dump):
    return focused_window_entry(dump, re.escape(PACKAGE) + r"/(?:" +
                                re.escape(PACKAGE) + r"\.|\.)?DisplayProbeActivity(?:['\s}\]]|$)")


def focused_on_probe(dump):
    return focused_probe_entry(dump) is not None


def resolve_home_package(output):
    components = [line.strip() for line in output.splitlines()
                  if re.fullmatch(r"[a-zA-Z0-9._]+/[a-zA-Z0-9._$]+", line.strip())]
    if len(components) != 1:
        raise RuntimeError(f"HOME: could not resolve one launcher component: {output[-400:]}")
    return components[0].split("/")[0]


def launcher_signature(windows, dispatcher, package, launcher_pid, systemui_pid):
    # The stock launcher can own an ANR dialog or still be creating its first
    # window even after sys.boot_completed. Never dismiss or ignore it.
    if any("Application Not Responding:" in line for line in windows.splitlines()
           if "mCurrentFocus" in line):
        raise RuntimeError("HOME: stock launcher/system ANR before fixture")
    focus = re.search(r"(?m)^\s*mCurrentFocus=([^\r\n]+)", windows)
    if not focus or not re.search(re.escape(package) + r"/", focus[1]):
        return None
    entry = focused_window_entry(dispatcher, re.escape(package) + r"/")
    if entry is None or any(not re.fullmatch(r"[1-9][0-9]*", pid)
                            for pid in (launcher_pid, systemui_pid)):
        return None
    return focus[1], entry, launcher_pid, systemui_pid


PIXEL_LAUNCHER = "com.google.android.apps.nexuslauncher"
LAUNCHER_MENU_LABELS = frozenset(("Wallpaper & style", "Widgets", "Apps list", "Home settings"))


def launcher_menu_signature(windows, dispatcher, package):
    if package != PIXEL_LAUNCHER or "Application Not Responding:" in windows:
        return None
    focus = re.search(r"(?m)^\s*mCurrentFocus=(Window\{[^\r\n}]+ u0 " +
                      re.escape(package) + r"\})\s*$", windows)
    if not focus:
        return None
    entry = focused_window_entry(dispatcher, re.escape(package) + r"(?:['\s}\]]|$)")
    return (focus[1], entry) if entry is not None else None


def exact_launcher_menu(xml, package):
    if package != PIXEL_LAUNCHER or len(xml) > 1024 * 1024:
        return False
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return False
    labels = [node.get("text") or node.get("content-desc") for node in root.iter("node")
              if node.get("package") == package and node.get("enabled") == "true"]
    return all(labels.count(label) == 1 for label in LAUNCHER_MENU_LABELS)


def dismiss_observed_launcher_menu(signature, package):
    # Only the observed stock HOME context menu, not an ANR or consent.
    # Fresh hierarchy and unchanged live focus are prerequisites.
    path = "/data/local/tmp/spc-launcher-menu.xml"
    try:
        adb("shell", "rm", "-f", path)
        adb("shell", "uiautomator", "dump", path, timeout=15)
        xml = adb("shell", "cat", path)
        if not exact_launcher_menu(xml, package):
            return False
        windows = adb("shell", "dumpsys", "window").decode(errors="replace")
        dispatcher = adb("shell", "dumpsys", "input").decode(errors="replace")
        if launcher_menu_signature(windows, dispatcher, package) != signature:
            return False
    except (OSError, ValueError, subprocess.SubprocessError):
        return False
    # Failed delivery is fatal, never retry input.
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    print("M07_LAUNCHER_MENU_DISMISSED exact_stock_menu=true single_back=true", flush=True)
    return True


def wait_for_launcher_ready(seconds=90, stable_seconds=8, allow_menu_dismissal=False):
    package = resolve_home_package(adb("shell", "cmd", "package", "resolve-activity", "--brief",
        "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME").decode())
    deadline = time.monotonic() + seconds
    previous = None
    stable_since = None
    menu_checked = False
    while True:
        windows = adb("shell", "dumpsys", "window").decode(errors="replace")
        dispatcher = adb("shell", "dumpsys", "input").decode(errors="replace")
        pids = []
        for name in (package, "com.android.systemui"):
            try:
                pids.append(adb("shell", "pidof", name).decode().strip())
            except subprocess.CalledProcessError:
                pids.append("")
        signature = launcher_signature(windows, dispatcher, package, *pids)
        if signature is None and allow_menu_dismissal and not menu_checked:
            menu = launcher_menu_signature(windows, dispatcher, package)
            if menu is not None:
                menu_checked = True
                dismiss_observed_launcher_menu(menu, package)
        now = time.monotonic()
        if signature is None:
            stable_since = None
        elif signature != previous or stable_since is None:
            stable_since = now
        if signature is not None and now - stable_since >= stable_seconds:
            print(f"M07_LAUNCHER_READY=PASS package={package} stable={now-stable_since:.2f}s", flush=True)
            return
        previous = signature
        if now >= deadline:
            raise RuntimeError("HOME: launcher did not present a stable input window")
        time.sleep(1)


def ready_signature(dump, system_ui_pid):
    entry = focused_probe_entry(dump)
    if entry is None or not re.fullmatch(r"[1-9][0-9]*", system_ui_pid):
        return None
    # A focus name can exist while a boot-time input channel is destroyed
    # and recreated. Track monitor/fixture channel identities where exposed.
    channels = tuple(sorted(set(match.group(1) for match in
        re.finditer(r"(?m)(?:channelName|name)='([^'\n]*(?:Gesture Monitor|DisplayProbeActivity)[^'\n]*)'", dump))))
    return entry, system_ui_pid, channels


def wait_for_input_focus(width, height, seconds=45, stable_seconds=8):
    deadline = time.monotonic() + seconds
    stable_since = None
    previous = None
    while True:
        result = adb("shell", "dumpsys", "input").decode(errors="replace")
        signature = None
        if focused_on_probe(result):
            # The #189 SystemUI gesture monitor died 5–7s after focus.
            # Observe a sustained coherent window/dispatcher generation
            # before the one actual touch; do not retry an injected event.
            try:
                pid = adb("shell", "pidof", "com.android.systemui").decode().strip()
            except subprocess.CalledProcessError:
                pid = ""
            _, image = capture()
            if image.size == (width, height) and content_matches(image, BEFORE):
                signature = ready_signature(result, pid)
        now = time.monotonic()
        if signature is None:
            stable_since = None
        elif signature != previous or stable_since is None:
            stable_since = now
        if signature is not None and now - stable_since >= stable_seconds:
            print(f"M07_DISPLAY_FOCUSED_INPUT=PASS display=0 stable={now-stable_since:.2f}s systemui_pid={signature[1]}", flush=True)
            return
        previous = signature
        if now >= deadline:
            raise RuntimeError("FOCUS: fixture not continuously rendered and input-ready on display 0")
        time.sleep(0.5)


def diagnostics():
    print("M07_DISPLAY_DIAGNOSTICS_BEGIN", flush=True)
    for service, terms in (("power", ("wakefulness", "display power", "interactive")),
                           ("display", ("state=", "mstate=", "displaydeviceinfo", "displayinfo{")),
                           ("window", ("mcurrentfocus", "mfocusedapp", "mhassurface", "keyguard")),
                           ("input", ("focusedwindow", "focusedapplication", "dispatchenabled", "dispatchfrozen", "touchstates")),
                           ("SurfaceFlinger", ("gles:", "display ", "activebuffer", "composition"))):
        try:
            result = adb("shell", "dumpsys", service, timeout=10).decode(errors="replace")
            matching = [line.strip()[:500] for line in result.splitlines()
                        if any(term in line.lower() for term in terms)]
            if service == "input":
                # Preserve actual named window entries, not only headings.
                lines = result.splitlines()
                for i, line in enumerate(lines):
                    if line.strip() in ("FocusedWindows:", "FocusedApplications:"):
                        matching.extend(entry.strip()[:500] for entry in lines[i:i + 5])
            print(f"{service}:\n" + "\n".join(matching[:35]), flush=True)
        except (OSError, subprocess.SubprocessError) as error:
            print(f"{service}: unavailable: {error}", flush=True)
    try:
        events = adb("shell", "logcat", "-d", "-s", "SPCDisplayProbe:I", "InputDispatcher:W", timeout=10).decode(errors="replace")
        print("probe events:\n" + "\n".join(line[:500] for line in events.splitlines()[-30:]), flush=True)
    except (OSError, subprocess.SubprocessError) as error:
        print(f"probe events: unavailable: {error}", flush=True)
    try:
        raw, image = capture()
        print(f"M07_DISPLAY_DIAGNOSTIC_CENTER={image.getpixel((image.width//2, image.height//2))}", flush=True)
        emit_compact("M07_DIAGNOSTIC_EMULATOR_DISPLAY", raw, focused=True)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        print(f"M07_DISPLAY_DIAGNOSTIC_CAPTURE_UNAVAILABLE={error}", flush=True)
    print("M07_DISPLAY_DIAGNOSTICS_END", flush=True)


def probe(fixture_apk=None):
    try:
        # Before any fixture launch/input, let Android complete the REAL
        # launcher first-window boot. No retry, force-close or ANR dismissal.
        # Only the exact stock HOME context menu may be closed once before
        # fixture installation. All original readiness checks still apply.
        wait_for_launcher_ready(allow_menu_dismissal=True)
        if fixture_apk is not None:
            adb("install", "-r", fixture_apk, timeout=60)
        adb("shell", "am", "force-stop", PACKAGE)
        result = adb("shell", "am", "start", "-W", "-n", COMPONENT).decode(errors="replace")
        if "Status: ok" not in result.splitlines():
            raise RuntimeError(f"Independent display probe could not launch: {result.strip()}")
        width, height = wait_for_content(BEFORE, "BEFORE_TOUCH")
        wait_for_input_focus(width, height)
        adb("shell", "input", "touchscreen", "-d", "0", "tap", str(width // 2), str(height // 2))
        if wait_for_content(AFTER, "AFTER_TOUCH") != (width, height):
            raise RuntimeError("Display dimensions changed during touch probe")
        adb("shell", "am", "force-stop", PACKAGE)
        print("M07_DISPLAY_INPUT_READY=PASS", flush=True)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        print(f"M07_DISPLAY_INPUT_READY=FAIL {error}", flush=True)
        diagnostics()
        raise SystemExit(1) from error


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--diagnostics-only", action="store_true")
    parser.add_argument("--launcher-only", action="store_true",
                        help="Observe a stable actual launcher before a cold-launch recording")
    parser.add_argument("--fixture-apk", help="Install the disposable fixture after launcher readiness")
    args = parser.parse_args()
    if args.diagnostics_only:
        diagnostics()
    elif args.launcher_only:
        wait_for_launcher_ready(seconds=45, stable_seconds=2)
    else:
        probe(args.fixture_apk)
