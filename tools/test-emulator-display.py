#!/usr/bin/env python3
"""Host regressions for the independent, non-mutating readiness check."""
import contextlib
from io import BytesIO, StringIO
import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image, ImageDraw

spec = importlib.util.spec_from_file_location("display_probe", Path(__file__).with_name("check-emulator-display.py"))
probe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(probe)


def screen(color, bars=False):
    frame = Image.new("RGB", (480, 1067), color)
    if bars:
        draw = ImageDraw.Draw(frame)
        draw.rectangle((390, 14, 420, 26), fill=(20, 200, 70))
        draw.rectangle((180, 1040, 300, 1043), fill="white")
    return frame


def focused_dump(component=probe.COMPONENT, display=0, enabled=True, frozen=False):
    return (f"  DispatchEnabled: {str(enabled).lower()}\n"
            f"  DispatchFrozen: {str(frozen).lower()}\n"
            "  FocusedApplications:\n"
            f"    displayId=0, name='{probe.COMPONENT}'\n"
            "  FocusedWindows:\n"
            f"    displayId={display}, name='{component}'\n"
            "  TouchStatesByDisplay: <no displays touched>\n").encode()


def png(image):
    out = BytesIO()
    image.save(out, "PNG")
    return out.getvalue()


class DisplayProbeTest(unittest.TestCase):
    def setUp(self):
        # Existing tests model the fixture itself; test the launcher preflight
        # independently with its real function and scripted observations.
        self.real_launcher_ready = probe.wait_for_launcher_ready
        patcher = patch.object(probe, "wait_for_launcher_ready")
        self.launcher_ready = patcher.start()
        self.addCleanup(patcher.stop)

    def test_launcher_resolution_and_anr_are_not_readiness(self):
        pkg = "com.google.android.apps.nexuslauncher"
        output = "priority=0 preferredOrder=0\n" + pkg + "/.NexusLauncherActivity\n"
        self.assertEqual(probe.resolve_home_package(output), pkg)
        with self.assertRaises(RuntimeError):
            probe.resolve_home_package("No activity found")
        dispatcher = focused_dump(pkg + "/.NexusLauncherActivity").decode()
        window = f"  mCurrentFocus=Window{{a123 u0 {pkg}/.NexusLauncherActivity}}"
        self.assertIsNotNone(probe.launcher_signature(window, dispatcher, pkg, "12", "13"))
        self.assertIsNone(probe.launcher_signature(window.replace(pkg, "other"), dispatcher, pkg, "12", "13"))
        self.assertIsNone(probe.launcher_signature(window, dispatcher, pkg, "", "13"))
        with self.assertRaises(RuntimeError):
            probe.launcher_signature(f"mCurrentFocus=Window{{a123 u0 Application Not Responding: {pkg}}}",
                                     dispatcher, pkg, "12", "13")

    def test_launcher_waits_for_stable_actual_window_before_fixture(self):
        pkg = "com.google.android.apps.nexuslauncher"
        component = pkg + "/.NexusLauncherActivity"
        window = f"mCurrentFocus=Window{{a123 u0 {component}}}".encode()
        windows = iter([b"mCurrentFocus=null", window, window, window, window])
        pids = iter([b"12", b"12", b"14", b"14", b"14"])
        def fake_adb(*args, **kwargs):
            if args[:4] == ("shell", "cmd", "package", "resolve-activity"):
                return component.encode()
            if args == ("shell", "dumpsys", "window"):
                return next(windows)
            if args == ("shell", "dumpsys", "input"):
                return focused_dump(component)
            if args == ("shell", "pidof", pkg):
                return next(pids)
            if args == ("shell", "pidof", "com.android.systemui"):
                return b"42"
            self.fail(f"unexpected adb command: {args}")
        with patch.object(probe, "adb", side_effect=fake_adb) as adb, \
             patch.object(probe.time, "monotonic", side_effect=[0, 1, 2, 8, 15, 16]), \
             patch.object(probe.time, "sleep"), contextlib.redirect_stdout(StringIO()) as output:
            self.real_launcher_ready()
        self.assertIn("M07_LAUNCHER_READY=PASS", output.getvalue())
        self.assertEqual(sum(call.args == ("shell", "dumpsys", "window") for call in adb.call_args_list), 5)
        self.assertFalse(any(call.args[:2] in (("shell", "am"), ("shell", "input")) for call in adb.call_args_list))

    def test_exact_stock_menu_can_be_closed_once_but_other_modals_cannot(self):
        pkg = probe.PIXEL_LAUNCHER
        window = f"mCurrentFocus=Window{{c6c0f67 u0 {pkg}}}"
        dispatcher = focused_dump(pkg).decode()
        signature = probe.launcher_menu_signature(window, dispatcher, pkg)
        self.assertIsNotNone(signature)
        self.assertIsNone(probe.launcher_menu_signature(window, focused_dump(pkg, display=1).decode(), pkg))
        self.assertIsNone(probe.launcher_menu_signature(window, focused_dump(pkg, frozen=True).decode(), pkg))
        self.assertIsNone(probe.launcher_menu_signature(window, dispatcher, "other"))
        self.assertIsNone(probe.launcher_menu_signature(window + "\nmCurrentFocus=Application Not Responding:", dispatcher, pkg))
        xml = ('<hierarchy>' + ''.join(
            f'<node package="{pkg}" enabled="true" text="{label.replace("&", "&amp;")}" />'
            for label in sorted(probe.LAUNCHER_MENU_LABELS)) + '</hierarchy>').encode()
        self.assertTrue(probe.exact_launcher_menu(xml, pkg))
        for bad in (b"<hierarchy>", xml.replace(b"Widgets", b"Cancel"),
                    xml.replace(pkg.encode(), b"com.android.systemui"),
                    xml.replace(b'enabled="true"', b'enabled="false"')):
            self.assertFalse(probe.exact_launcher_menu(bad, pkg))
        with patch.object(probe, "adb", side_effect=[b"", b"", xml, window.encode(),
                          dispatcher.encode(), b""]) as adb, contextlib.redirect_stdout(StringIO()):
            self.assertTrue(probe.dismiss_observed_launcher_menu(signature, pkg))
            self.assertEqual(adb.call_args_list[-1].args, ("shell", "input", "keyevent", "KEYCODE_BACK"))
            self.assertEqual(sum(call.args[:2] == ("shell", "input") for call in adb.call_args_list), 1)
        with patch.object(probe, "adb", side_effect=[b"", b"", xml, b"mCurrentFocus=null",
                          dispatcher.encode()]) as adb:
            self.assertFalse(probe.dismiss_observed_launcher_menu(signature, pkg))
            self.assertFalse(any(call.args[:2] == ("shell", "input") for call in adb.call_args_list))

    def test_popup_observation_never_replaces_stable_launcher_gate(self):
        pkg = probe.PIXEL_LAUNCHER
        component = pkg + "/.NexusLauncherActivity"
        popup = f"mCurrentFocus=Window{{c6c0f67 u0 {pkg}}}".encode()
        home = f"mCurrentFocus=Window{{a123 u0 {component}}}".encode()
        windows = iter((popup, popup, home, home))
        dispatchers = iter((focused_dump(pkg), focused_dump(pkg), focused_dump(component), focused_dump(component)))
        def fake_adb(*args, **kwargs):
            if args[:4] == ("shell", "cmd", "package", "resolve-activity"):
                return component.encode()
            if args == ("shell", "dumpsys", "window"):
                return next(windows)
            if args == ("shell", "dumpsys", "input"):
                return next(dispatchers)
            if args[:2] == ("shell", "pidof"):
                return b"42"
            self.fail(f"unexpected adb command: {args}")
        with patch.object(probe, "adb", side_effect=fake_adb), \
             patch.object(probe, "dismiss_observed_launcher_menu", return_value=True) as dismiss, \
             patch.object(probe.time, "monotonic", side_effect=[0, 1, 2, 3, 11]), \
             patch.object(probe.time, "sleep"), contextlib.redirect_stdout(StringIO()) as output:
            self.real_launcher_ready(allow_menu_dismissal=True)
        dismiss.assert_called_once()
        self.assertIn("M07_LAUNCHER_READY=PASS", output.getvalue())
        self.assertIn("stable=8.00s", output.getvalue())

    def test_launcher_anr_stops_before_first_fixture_action(self):
        self.launcher_ready.side_effect = RuntimeError("HOME: stock launcher/system ANR before fixture")
        with patch.object(probe, "adb") as adb, patch.object(probe, "diagnostics") as diag, \
             contextlib.redirect_stdout(StringIO()) as output:
            with self.assertRaises(SystemExit):
                probe.probe("fixture.apk")
        adb.assert_not_called()
        diag.assert_called_once()
        self.assertIn("M07_DISPLAY_INPUT_READY=FAIL HOME: stock launcher/system ANR", output.getvalue())

    def test_black_content_with_visible_system_bars_fails_both_states(self):
        black = screen((0, 0, 0), bars=True)
        self.assertFalse(probe.content_matches(black, probe.BEFORE))
        self.assertFalse(probe.content_matches(black, probe.AFTER))
        self.assertTrue(probe.content_matches(screen(probe.BEFORE, bars=True), probe.BEFORE))
        self.assertTrue(probe.content_matches(screen(probe.AFTER, bars=True), probe.AFTER))

    def test_stale_content_or_small_colored_overlay_cannot_pass(self):
        self.assertFalse(probe.content_matches(screen(probe.BEFORE), probe.AFTER))
        frame = screen((0, 0, 0))
        ImageDraw.Draw(frame).rectangle((220, 510, 260, 550), fill=probe.AFTER)
        self.assertFalse(probe.content_matches(frame, probe.AFTER))
        self.assertFalse(probe.content_matches(Image.new("RGB", (1, 1), probe.AFTER), probe.AFTER))

    def test_actual_command_sequence_passes_after_exactly_one_touch(self):
        calls = []
        frames = iter([screen(probe.BEFORE), screen(probe.BEFORE), screen(probe.BEFORE), screen(probe.AFTER)])
        def fake_adb(*args, **kwargs):
            calls.append(args)
            if args[:4] == ("shell", "am", "start", "-W"):
                return b"Status: ok\n"
            if args == ("shell", "dumpsys", "input"):
                return focused_dump()
            if args == ("shell", "pidof", "com.android.systemui"):
                return b"1234"
            if args == ("exec-out", "screencap", "-p"):
                return png(next(frames))
            return b""
        with patch.object(probe, "adb", side_effect=fake_adb), \
             patch.object(probe.time, "monotonic", side_effect=[0, 0, 1, 9, 10]), \
             patch.object(probe.time, "sleep"), contextlib.redirect_stdout(StringIO()) as output:
            probe.probe("fixture.apk")
        self.launcher_ready.assert_called_once_with(allow_menu_dismissal=True)
        self.assertEqual(calls, [("install", "-r", "fixture.apk"),
                                ("shell", "am", "force-stop", probe.PACKAGE),
                                ("shell", "am", "start", "-W", "-n", probe.COMPONENT),
                                ("exec-out", "screencap", "-p"),
                                ("shell", "dumpsys", "input"),
                                ("shell", "pidof", "com.android.systemui"),
                                ("exec-out", "screencap", "-p"),
                                ("shell", "dumpsys", "input"),
                                ("shell", "pidof", "com.android.systemui"),
                                ("exec-out", "screencap", "-p"),
                                ("shell", "input", "touchscreen", "-d", "0", "tap", "240", "533"),
                                ("exec-out", "screencap", "-p"),
                                ("shell", "am", "force-stop", probe.PACKAGE)])
        self.assertIn("M07_DISPLAY_INPUT_READY=PASS", output.getvalue())

    def test_black_before_touch_fails_without_injecting_input(self):
        with patch.object(probe, "adb", return_value=b"Status: ok\n") as adb, \
             patch.object(probe, "capture", return_value=(b"", screen((0, 0, 0), bars=True))), \
             patch.object(probe.time, "monotonic", side_effect=[0, 21]), \
             patch.object(probe, "diagnostics") as diag, contextlib.redirect_stdout(StringIO()) as output:
            with self.assertRaises(SystemExit) as failure:
                probe.probe()
        self.assertEqual(failure.exception.code, 1)
        self.assertFalse(any(call.args[:2] == ("shell", "input") for call in adb.call_args_list))
        diag.assert_called_once()
        self.assertIn("M07_DISPLAY_INPUT_READY=FAIL BEFORE_TOUCH", output.getvalue())
        self.assertNotIn("M07_DISPLAY_INPUT_READY=PASS", output.getvalue())

    def test_focus_requires_actual_window_on_display_zero_and_live_dispatch(self):
        self.assertTrue(probe.focused_on_probe(focused_dump().decode()))
        self.assertTrue(probe.focused_on_probe(focused_dump(probe.PACKAGE + "/" + probe.PACKAGE + ".DisplayProbeActivity").decode()))
        for dump in (focused_dump("com.android.systemui/.Other"),
                     focused_dump(probe.COMPONENT + "Extra"), focused_dump(display=1),
                     focused_dump(enabled=False), focused_dump(frozen=True),
                     focused_dump().replace(b"  FocusedWindows:", b"  OtherWindows:")):
            self.assertFalse(probe.focused_on_probe(dump.decode()), dump)

    def test_red_frame_without_focus_fails_before_touch(self):
        def fake_adb(*args, **kwargs):
            if args[:4] == ("shell", "am", "start", "-W"):
                return b"Status: ok\n"
            return focused_dump("com.android.systemui/.Other")
        with patch.object(probe, "adb", side_effect=fake_adb) as adb, \
             patch.object(probe, "capture", return_value=(b"", screen(probe.BEFORE))), \
             patch.object(probe.time, "monotonic", side_effect=[0, 0, 46]), \
             patch.object(probe, "diagnostics") as diag, contextlib.redirect_stdout(StringIO()) as output:
            with self.assertRaises(SystemExit):
                probe.probe()
        self.assertFalse(any(call.args[:2] == ("shell", "input") for call in adb.call_args_list))
        self.assertIn("M07_DISPLAY_INPUT_READY=FAIL FOCUS", output.getvalue())
        diag.assert_called_once()

    def test_focus_wait_observes_without_reinjecting_and_rejects_stale_frame(self):
        dumps = iter([focused_dump(display=1), focused_dump(), focused_dump(), focused_dump()])
        frames = iter([screen(probe.AFTER), screen(probe.BEFORE), screen(probe.BEFORE)])
        def fake_adb(*args, **kwargs):
            return b"1234" if args == ("shell", "pidof", "com.android.systemui") else next(dumps)
        with patch.object(probe, "adb", side_effect=fake_adb) as adb, \
             patch.object(probe, "capture", side_effect=lambda: (b"", next(frames))), \
             patch.object(probe.time, "monotonic", side_effect=[0, 1, 2, 3, 11]), \
             patch.object(probe.time, "sleep"), contextlib.redirect_stdout(StringIO()) as output:
            probe.wait_for_input_focus(480, 1067)
        self.assertEqual(sum(call.args == ("shell", "dumpsys", "input") for call in adb.call_args_list), 4)
        self.assertFalse(any(call.args[:2] == ("shell", "input") for call in adb.call_args_list))
        self.assertIn("M07_DISPLAY_FOCUSED_INPUT=PASS", output.getvalue())

    def test_systemui_or_channel_replacement_restarts_stability_window(self):
        def dump(channel):
            return focused_dump() + f"  channelName='[Gesture Monitor] swipe-up {channel}'\n".encode()
        # Stable window for 6s, then monitor/PID replacement. No input
        # readiness until the new generation survives the full 8s.
        dumps = iter([dump(1), dump(1), dump(2), dump(2), dump(2)])
        pids = iter([b"1234", b"1234", b"5678", b"5678", b"5678"])
        def fake_adb(*args, **kwargs):
            return next(pids) if args == ("shell", "pidof", "com.android.systemui") else next(dumps)
        with patch.object(probe, "adb", side_effect=fake_adb) as adb, \
             patch.object(probe, "capture", return_value=(b"", screen(probe.BEFORE))), \
             patch.object(probe.time, "monotonic", side_effect=[0, 1, 7, 8, 15, 16]), \
             patch.object(probe.time, "sleep"), contextlib.redirect_stdout(StringIO()) as output:
            probe.wait_for_input_focus(480, 1067)
        self.assertEqual(sum(call.args == ("shell", "dumpsys", "input") for call in adb.call_args_list), 5)
        self.assertIn("stable=8.00s systemui_pid=5678", output.getvalue())
        self.assertIsNone(probe.ready_signature(dump(1).decode(), ""))
        self.assertNotEqual(probe.ready_signature(dump(1).decode(), "1234"),
                            probe.ready_signature(dump(2).decode(), "1234"))

    def test_missing_touch_result_fails_without_repeated_input(self):
        with patch.object(probe, "adb", return_value=b"Status: ok\n") as adb, \
             patch.object(probe, "capture", return_value=(b"", screen(probe.BEFORE))), \
             patch.object(probe, "wait_for_input_focus"), \
             patch.object(probe.time, "monotonic", side_effect=[0, 0, 21]), \
             patch.object(probe, "diagnostics") as diag, contextlib.redirect_stdout(StringIO()) as output:
            with self.assertRaises(SystemExit):
                probe.probe()
        self.assertEqual(sum(call.args[:2] == ("shell", "input") for call in adb.call_args_list), 1)
        diag.assert_called_once()
        self.assertIn("M07_DISPLAY_INPUT_READY=FAIL AFTER_TOUCH", output.getvalue())

    def test_failed_launch_or_capture_is_fatal(self):
        for error in (b"Error: Activity not started\n", subprocess.TimeoutExpired("adb", 15), b"Status: ok\n"):
            with self.subTest(error=error), patch.object(probe, "adb") as adb, \
                 patch.object(probe, "diagnostics") as diag, contextlib.redirect_stdout(StringIO()) as output:
                adb.side_effect = [b"", error, b"not PNG"]
                with self.assertRaises(SystemExit):
                    probe.probe()
                self.assertIn("M07_DISPLAY_INPUT_READY=FAIL", output.getvalue())
                diag.assert_called_once()

    def test_dispatcher_blocks_all_lanes_when_probe_is_unhealthy(self):
        dispatcher = Path(__file__).with_name("run-m07-emulator-lane.sh").resolve()
        for lane in ("connected", "connected-extra", "recovery"):
            with self.subTest(lane=lane), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                fixture = root / "m06fixture/build/outputs/apk/debug/m06fixture-debug.apk"
                fixture.parent.mkdir(parents=True)
                fixture.write_bytes(b"mock fixture")
                for name, script in (("adb", "#!/bin/sh\nif [ \"$1 $2 $3\" = 'shell getprop ro.build.version.sdk' ]; then echo 37; fi\n"),
                                     ("python3", "#!/bin/sh\n[ \"$1\" = tools/check-emulator-display.py ] || exit 99\necho MOCK_UNHEALTHY_DISPLAY\nexit 1\n")):
                    executable = root / name
                    executable.write_text(script)
                    executable.chmod(0o755)
                result = subprocess.run(["bash", str(dispatcher), lane], cwd=root,
                                        env={**os.environ, "PATH": str(root) + ":" + os.environ["PATH"],
                                             "RUNNER_TEMP": str(root)}, capture_output=True, text=True, timeout=10)
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertEqual((root / "spc-emulator-stages.txt").read_text(), "boot:START\n")
                self.assertIn("MOCK_UNHEALTHY_DISPLAY", result.stdout)

    def test_diagnostics_use_separate_label_and_continue_after_adb_failure(self):
        raw = png(screen((0, 0, 0), bars=True))
        with patch.object(probe, "adb", side_effect=[subprocess.TimeoutExpired("adb", 10)] + [b"focus"] * 5 + [raw]), \
             contextlib.redirect_stdout(StringIO()) as output:
            probe.diagnostics()
        self.assertIn("power: unavailable", output.getvalue())
        self.assertIn("M07_DIAGNOSTIC_EMULATOR_DISPLAY_WEBP_BASE64_END", output.getvalue())
        self.assertIn("M07_DISPLAY_DIAGNOSTICS_END", output.getvalue())
        self.assertNotIn("M07_DISPLAY_INPUT_READY=PASS", output.getvalue())


if __name__ == "__main__":
    unittest.main()
