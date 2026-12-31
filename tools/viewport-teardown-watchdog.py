#!/usr/bin/env python3
"""Bound post-viewport orphan lifetime on the disposable hosted Linux runner.

The pinned action still owns the ordinary adb emu kill. Arm only after the
complete viewport ledger, and signal only current-job, same-UID SDK processes
identified before shutdown. pidfds prevent signalling recycled numeric PIDs.
"""
import os
from pathlib import Path
import select
import signal
import subprocess
import sys
import time

EXPECTED = "boot:START\nboot:PASS\nviewport:START\nviewport:PASS\n"
EMULATOR_NAMES = {"emulator", "qemu-system-x86_64", "qemu-system-x86_64-headless",
                  "netsimd", "crashpad_handler"}
QEMU_NAMES = {"qemu-system-x86_64", "qemu-system-x86_64-headless"}


def process_kind(exe, argv, sdk):
    if exe.is_relative_to(sdk / "emulator") and exe.name in EMULATOR_NAMES:
        return exe.name
    if exe == sdk / "platform-tools" / "adb" and b"fork-server" in argv and b"server" in argv:
        return "adb-server"
    return None


def owned_identity(entry, sdk, tracking):
    try:
        if entry.stat().st_uid != os.getuid():
            return None
        exe = (entry / "exe").resolve(strict=True)
        argv = (entry / "cmdline").read_bytes().split(b"\0")
        kind = process_kind(exe, argv, sdk)
        if kind is None:
            return None
        if b"RUNNER_TRACKING_ID=" + tracking not in (entry / "environ").read_bytes().split(b"\0"):
            return None
        # Linux /proc stat field 22 (starttime), after the closing comm paren.
        start = (entry / "stat").read_text().rsplit(")", 1)[1].split()[19]
        return kind, start
    except (OSError, ValueError, IndexError):
        return None


def collect(sdk, tracking, proc=Path("/proc")):
    targets = []
    try:
        for entry in proc.iterdir():
            if not entry.name.isdecimal():
                continue
            identity = owned_identity(entry, sdk, tracking)
            if identity is None:
                continue
            try:
                fd = os.pidfd_open(int(entry.name))
            except ProcessLookupError:
                continue
            if owned_identity(entry, sdk, tracking) != identity:
                os.close(fd)
                continue
            targets.append((fd, identity[0]))
        return targets
    except BaseException:
        for fd, _ in targets:
            os.close(fd)
        raise


def alive(targets):
    poller = select.poll()
    for fd, _ in targets:
        poller.register(fd, select.POLLIN)
    exited = {fd for fd, _ in poller.poll(0)}
    return [(fd, kind) for fd, kind in targets if fd not in exited]


def settle(targets, seconds):
    deadline = time.monotonic() + seconds
    remaining = alive(targets)
    while remaining and time.monotonic() < deadline:
        time.sleep(min(.1, max(0, deadline - time.monotonic())))
        remaining = alive(remaining)
    return remaining


def finish(targets, grace=25, term=8, kill=5):
    # Normal action shutdown gets the entire grace period. No extra adb command.
    remaining = settle(targets, grace)
    for sig, duration in ((signal.SIGTERM, term), (signal.SIGKILL, kill)):
        if not remaining:
            break
        for fd, kind in remaining:
            try:
                signal.pidfd_send_signal(fd, sig)
                print(f"VIEWPORT_TEARDOWN_SIGNAL {sig.name} {kind}", flush=True)
            except ProcessLookupError:
                pass
        remaining = settle(remaining, duration)
    print("VIEWPORT_TEARDOWN_DONE remaining=" + str(len(remaining)), flush=True)
    return not remaining


def arm():
    temp = Path(os.environ["RUNNER_TEMP"])
    log = temp / "spc-viewport-teardown.txt"
    with log.open("w") as output:
        def refuse(reason):
            print("VIEWPORT_TEARDOWN_REFUSED " + reason, file=output, flush=True)
        if os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted" or sys.platform != "linux":
            return refuse("not disposable hosted Linux")
        if (temp / "spc-emulator-stages.txt").read_text() != EXPECTED:
            raise RuntimeError("Refuse teardown before exact viewport PASS ledger")
        tracking = os.environ.get("RUNNER_TRACKING_ID", "").encode()
        port = os.environ.get("EMULATOR_PORT", "")
        serial = os.environ.get("ANDROID_SERIAL", "")
        if not tracking or not port.isdecimal() or serial != "emulator-" + port:
            return refuse("missing job or serial identity")
        if not hasattr(os, "pidfd_open") or not hasattr(signal, "pidfd_send_signal"):
            return refuse("pidfd unsupported")
        sdk = Path(os.environ["ANDROID_HOME"]).resolve(strict=True)
        try:
            result = subprocess.run([str(sdk / "platform-tools" / "adb"), "devices"],
                                    text=True, capture_output=True, timeout=8, check=True)
        except (OSError, subprocess.SubprocessError):
            return refuse("cannot verify sole emulator")
        devices = [line.split() for line in result.stdout.splitlines()
                   if line.strip() and not line.startswith("List of devices attached")]
        if devices != [[serial, "device"]]:
            return refuse("not exactly one ready emulator")
        targets = collect(sdk, tracking)
        try:
            if sum(kind in QEMU_NAMES for _, kind in targets) != 1:
                return refuse("cannot prove unique job-owned QEMU")
            fds = tuple(fd for fd, _ in targets)
            print("VIEWPORT_TEARDOWN_ARMED " + ",".join(kind for _, kind in targets),
                  file=output, flush=True)
            subprocess.Popen([sys.executable, str(Path(__file__).resolve()), "--watch",
                              *[f"{fd}:{kind}" for fd, kind in targets]],
                             stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT,
                             start_new_session=True, pass_fds=fds)
        finally:
            for fd, _ in targets:
                os.close(fd)


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1] == "--watch":
        handles = [(int(arg.split(":", 1)[0]), arg.split(":", 1)[1]) for arg in sys.argv[2:]]
        try:
            sys.exit(0 if finish(handles) else 1)
        finally:
            for fd, _ in handles:
                os.close(fd)
    else:
        arm()
