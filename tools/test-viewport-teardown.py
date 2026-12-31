#!/usr/bin/env python3
import importlib.util
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("watchdog", Path(__file__).with_name("viewport-teardown-watchdog.py"))
w = importlib.util.module_from_spec(spec)
spec.loader.exec_module(w)


class WatchdogTest(unittest.TestCase):
    def test_exact_executable_scope(self):
        sdk = Path("/sdk")
        self.assertEqual("qemu-system-x86_64-headless", w.process_kind(sdk / "emulator/qemu/qemu-system-x86_64-headless", [], sdk))
        self.assertEqual("adb-server", w.process_kind(sdk / "platform-tools/adb", [b"fork-server", b"server"], sdk))
        self.assertIsNone(w.process_kind(sdk / "platform-tools/adb", [b"emu", b"kill"], sdk))
        self.assertIsNone(w.process_kind(Path("/other/emulator/qemu-system-x86_64"), [], sdk))
        self.assertIsNone(w.process_kind(sdk / "emulator/unknown", [], sdk))

    def test_exact_job_identity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            sdk = root / "sdk"
            exe = sdk / "emulator/qemu-system-x86_64-headless"
            exe.parent.mkdir(parents=True)
            exe.touch()
            entry = root / "123"
            entry.mkdir()
            (entry / "exe").symlink_to(exe)
            (entry / "cmdline").write_bytes(b"emulator\0")
            (entry / "stat").write_text("123 (name) " + " ".join(["S"] + ["0"] * 18 + ["42"]))
            (entry / "environ").write_bytes(b"RUNNER_TRACKING_ID=another\0")
            self.assertIsNone(w.owned_identity(entry, sdk, b"job"))
            (entry / "environ").write_bytes(b"RUNNER_TRACKING_ID=job\0")
            self.assertEqual((exe.name, "42"), w.owned_identity(entry, sdk, b"job"))

    def test_changed_identity_never_retained(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "123").mkdir()
            fd = os.open("/dev/null", os.O_RDONLY)
            with patch.object(w, "owned_identity", side_effect=[("qemu-system-x86_64", "1"), ("qemu-system-x86_64", "2")]), patch.object(w.os, "pidfd_open", return_value=fd):
                self.assertEqual([], w.collect(Path("/sdk"), b"job", root))
            with self.assertRaises(OSError):
                os.fstat(fd)

    @unittest.skipUnless(hasattr(os, "pidfd_open"), "Linux pidfds required")
    def test_live_and_exited_pidfds(self):
        child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
        other = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
        fd = os.pidfd_open(child.pid)
        try:
            self.assertTrue(w.finish([(fd, "synthetic")], grace=0, term=2, kill=1))
            self.assertEqual(-signal.SIGTERM, child.wait(timeout=2))
            self.assertEqual([], w.alive([(fd, "synthetic")]))
            self.assertIsNone(other.poll())
        finally:
            os.close(fd)
            for process in (child, other):
                if process.poll() is None:
                    process.kill()
                process.wait(timeout=3)

    @unittest.skipUnless(hasattr(os, "pidfd_open"), "Linux pidfds required")
    def test_term_resistant_child(self):
        child = subprocess.Popen([sys.executable, "-c", "import signal,time; signal.signal(signal.SIGTERM,signal.SIG_IGN); print('ready',flush=True); time.sleep(60)"], stdout=subprocess.PIPE, text=True)
        fd = os.pidfd_open(child.pid)
        try:
            self.assertEqual("ready", child.stdout.readline().strip())
            self.assertTrue(w.finish([(fd, "synthetic")], grace=0, term=.1, kill=2))
            self.assertEqual(-signal.SIGKILL, child.wait(timeout=2))
        finally:
            os.close(fd)
            if child.poll() is None:
                child.kill()
            child.wait(timeout=3)
            child.stdout.close()

    def test_arm_only_exact_single_emulator(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "spc-emulator-stages.txt").write_text(w.EXPECTED)
            env = {"RUNNER_TEMP": tmp, "RUNNER_ENVIRONMENT": "github-hosted",
                   "RUNNER_TRACKING_ID": "job", "EMULATOR_PORT": "5554",
                   "ANDROID_SERIAL": "emulator-5554", "ANDROID_HOME": tmp}
            with patch.dict(os.environ, env):
                for stdout in ("List of devices attached\nemulator-5554\tdevice\nother\tdevice\n",
                               "List of devices attached\nemulator-5554\toffline\n"):
                    with patch.object(w.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout, "")), patch.object(w, "collect") as collect:
                        w.arm()
                        collect.assert_not_called()
                stdout = "List of devices attached\nemulator-5554\tdevice\n"
                fd = os.open("/dev/null", os.O_RDONLY)
                with patch.object(w.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout, "")), patch.object(w, "collect", return_value=[(fd, "qemu-system-x86_64-headless")]), patch.object(w.subprocess, "Popen") as launch:
                    w.arm()
                    self.assertEqual((fd,), launch.call_args.kwargs["pass_fds"])
                    self.assertTrue(launch.call_args.kwargs["start_new_session"])
                    self.assertIn("--watch", launch.call_args.args[0])
                with self.assertRaises(OSError):
                    os.fstat(fd)

    def test_refuse_ambiguous_qemu(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "spc-emulator-stages.txt").write_text(w.EXPECTED)
            env = {"RUNNER_TEMP": tmp, "RUNNER_ENVIRONMENT": "github-hosted",
                   "RUNNER_TRACKING_ID": "job", "EMULATOR_PORT": "5554",
                   "ANDROID_SERIAL": "emulator-5554", "ANDROID_HOME": tmp}
            stdout = "List of devices attached\nemulator-5554\tdevice\n"
            fds = [os.open("/dev/null", os.O_RDONLY) for _ in range(2)]
            with patch.dict(os.environ, env), patch.object(w.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout, "")), patch.object(w, "collect", return_value=[(fd, "qemu-system-x86_64") for fd in fds]), patch.object(w.subprocess, "Popen") as launch:
                w.arm()
                launch.assert_not_called()
            self.assertIn("cannot prove unique", (root / "spc-viewport-teardown.txt").read_text())
            for fd in fds:
                with self.assertRaises(OSError):
                    os.fstat(fd)

    def test_refuse_before_pass(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {"RUNNER_TEMP": tmp, "RUNNER_ENVIRONMENT": "github-hosted"}):
            (Path(tmp) / "spc-emulator-stages.txt").write_text("boot:PASS\nviewport:START\n")
            with patch.object(w, "collect") as collect, self.assertRaises(RuntimeError):
                w.arm()
            collect.assert_not_called()

    def test_refuse_unowned_runner(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, {"RUNNER_TEMP": tmp, "RUNNER_ENVIRONMENT": "self-hosted"}):
            with patch.object(w, "collect") as collect:
                w.arm()
            collect.assert_not_called()
            self.assertIn("REFUSED", (Path(tmp) / "spc-viewport-teardown.txt").read_text())


if __name__ == "__main__":
    unittest.main()
