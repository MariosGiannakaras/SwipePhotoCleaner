#!/usr/bin/env python3
"""Fail-closed physical-display frame oracle and recorder handshake tests."""
import importlib.util
import io
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from PIL import Image, ImageDraw

TOOLS = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("swipe_motion", TOOLS / "verify-swipe-motion.py")
swipe = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = swipe
spec.loader.exec_module(swipe)
spec = importlib.util.spec_from_file_location("motion_avd", TOOLS / "configure-motion-avd.py")
avd = importlib.util.module_from_spec(spec)
spec.loader.exec_module(avd)



def photo(path, blue, marker):
    im = Image.new("RGB", (360,800), (255,255,0))
    draw = ImageDraw.Draw(im)
    if blue is not None:
        draw.rectangle((0,0,180,799), fill=(255-blue,255-blue,blue))
    if marker:
        draw.rectangle((170,725,190,745), fill=(255,0,255) if marker=="held" else (0,255,255))
    im.save(path)


def synthetic(root, values=None):
    if values is None:
        values = [(255,"held"),(255,"held"),(205,"accepted"),(155,"accepted"),(100,"accepted"),
                  (None,"accepted"),(None,"accepted")]
    frames = []
    for i,(blue,marker) in enumerate(values):
        p=root/f"fixture-{i:04d}.png"
        photo(p,blue,marker)
        frames.append(swipe.inspect_frame(p,i*.05))
    return frames


class SwipeMotionTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name)

    def tearDown(self):
        self.temp.cleanup()

    def test_avd_config_changes_only_motion_physical_profile(self):
        path = self.root / "config.ini"
        original = "hw.lcd.width=1080\nhw.lcd.height=2400\nhw.lcd.density=420\nskin.name=1080x2400\nhw.cpu.ncore=3\ndisk.dataPartition.size=7G\n"
        for lane in ("connected", "connected-extra", "recovery", "viewport"):
            path.write_text(original)
            self.assertFalse(avd.configure(lane, path))
            self.assertEqual(path.read_text(), original)
        self.assertTrue(avd.configure("motion",path))
        config = dict(l.split("=",1) for l in path.read_text().splitlines())
        self.assertEqual(config, {**avd.NEW, "hw.cpu.ncore":"3","disk.dataPartition.size":"7G"})
        self.assertEqual(1080/420, int(config["hw.lcd.width"])/int(config["hw.lcd.density"]))
        self.assertEqual(2400/420, int(config["hw.lcd.height"])/int(config["hw.lcd.density"]))
        for wrong in ("hw.lcd.density=440", "hw.lcd.density=420\nhw.lcd.density=420"):
            mutated = original.replace("hw.lcd.density=420",wrong)
            path.write_text(mutated)
            with self.assertRaises(ValueError):
                avd.configure("motion",path)
            self.assertEqual(path.read_text(),mutated)

    def test_motion_display_requires_physical_size_density_and_pixels(self):
        def png(size):
            stream=io.BytesIO()
            Image.new("RGB",size).save(stream,format="PNG")
            return stream.getvalue()
        for size,density,raster,ok in (
            (b"Physical size: 540x1200",b"Physical density: 210",(540,1200),True),
            (b"Physical size: 1080x2400\nOverride size: 540x1200",b"Physical density: 210",(540,1200),False),
            (b"Physical size: 540x1200",b"Physical density: 420\nOverride density: 210",(540,1200),False),
            (b"Physical size: 540x1200",b"Physical density: 210",(1080,2400),False),
        ):
            with self.subTest(size=size,density=density,raster=raster),patch.object(swipe,"adb",side_effect=[size,density,png(raster)]):
                if ok:
                    swipe.assert_motion_display()
                else:
                    with self.assertRaises(AssertionError):
                        swipe.assert_motion_display()

    def test_calibration_observes_actual_order_without_passing_app_labels(self):
        for mode in ("success","abrupt","failed-start","tap-failed"):
            with self.subTest(mode=mode):
                calls = []
                frames = synthetic(self.root, None if mode=="success" else [(255,"held"),(None,"accepted"),(None,"accepted")])
                def adb(*args,**kwargs):
                    calls.append(args)
                    if "tap" in args and mode=="tap-failed":
                        raise AssertionError("tap failed")
                    return b"Status: ok\n" if "start" in args else b""
                def console(*args):
                    calls.append(("console",args[0]))
                    if args[0]=="start" and mode=="failed-start":
                        raise AssertionError("recorder start failed")
                with patch.object(swipe,"assert_motion_display"),patch.object(swipe,"adb",side_effect=adb),patch.object(swipe,"console",side_effect=console),patch.object(swipe.time,"sleep"),patch.object(swipe,"decode",return_value=frames),patch.object(swipe,"diagnostics") as diag,patch.object(swipe,"emit_compact") as emit:
                    if mode=="success":
                        swipe.calibrate(self.root)
                    else:
                        with self.assertRaises(AssertionError):
                            swipe.calibrate(self.root)
                    self.assertEqual(diag.call_count,int(mode=="abrupt"))
                    emit.assert_not_called()
                self.assertEqual(calls.count(("console","start")),1)
                self.assertEqual(calls.count(("console","stop")),int(mode!="failed-start"))
                self.assertEqual(sum("tap" in c for c in calls),int(mode!="failed-start"))
                self.assertEqual(sum("force-stop" in c for c in calls),2)

    def test_failure_trace_preserves_delayed_blend_timing_without_pass_labels(self):
        # #210: the accepted marker changed while photo motion stalled, then
        # only two distinct blends were observed within the original bound.
        frames = synthetic(self.root, [(255, "held")]*2 + [(255, "accepted")]*9 +
                           [(205, "accepted"), (145, "accepted"), (None, "accepted")]*2)
        with patch.object(swipe, "emit_compact") as emit, patch("builtins.print") as log:
            swipe.diagnostics("right", frames)
        trace = log.call_args.args[0]
        self.assertIn("SWIPE_HOST_FAILURE_FRAME_TRACE direction=right", trace)
        self.assertIn(swipe.describe(frames[11]), trace)
        self.assertIn(swipe.describe(frames[12]), trace)
        self.assertEqual(emit.call_count, 1)
        self.assertEqual(emit.call_args.args[0], "SPC_REAL_RELEASE_RIGHT_DIAGNOSTIC")
        with self.assertRaisesRegex(AssertionError, "Need >=3"):
            swipe.select(frames, 3)

    def test_wrong_physical_resolution_fails_before_decode(self):
        video = self.root / "wrong.webm"
        video.write_bytes(b"fixture")
        metadata = b'{"streams":[{"width":1080,"height":2400}],"frames":[]}'
        with patch.object(swipe.subprocess, "run", return_value=subprocess.CompletedProcess([],0,stdout=metadata)) as command:
            with self.assertRaisesRegex(AssertionError, "Unexpected physical recorder size"):
                swipe.decode(video,self.root/"frames",expected_size=swipe.CAPTURE_SIZE)
        self.assertEqual(command.call_count,1)

    def test_selects_actual_held_three_blends_and_settled_endpoint(self):
        frames=synthetic(self.root)
        chosen=swipe.select(frames,30)
        self.assertEqual(tuple(f.path for f in chosen),tuple(frames[i].path for i in (1,2,3,4,6)))
        # A visible edge can lie outside the central classification region.
        # The first qualifying sample must not be exported as SETTLED.
        early = frames[5].path
        with Image.open(early) as source:
            image = source.convert("RGB")
        ImageDraw.Draw(image).rectangle((345,360,359,700), fill=(120,120,135))
        image.save(early)
        frames[5] = swipe.inspect_frame(early, frames[5].at)
        self.assertGreater(frames[5].yellow, frames[5].total * .9)
        self.assertEqual(swipe.select(frames,30)[-1].path,frames[-1].path)
        with Image.open(frames[-1].path) as last:
            self.assertEqual(last.getpixel((355,500)), (255,255,0))
        self.assertGreater(chosen[1].mixed_blue,chosen[2].mixed_blue)
        self.assertGreater(chosen[2].mixed_blue,chosen[3].mixed_blue)

    def test_rejects_abrupt_swap_and_duplicate_blend(self):
        for values in (
            [(255,"held"),(None,"accepted"),(None,"accepted")],
            [(255,"held"),(155,"accepted"),(155,"accepted"),(155,"accepted"),(None,"accepted")],
        ):
            with self.subTest(values=values),self.assertRaisesRegex(AssertionError,"distinct"):
                swipe.select(synthetic(self.root,values),0)

    def test_rejects_missing_marker_and_reversal(self):
        for values in (
            [(255,"held"),(205,None),(155,None),(100,None),(None,None)],
            [(255,"held"),(205,"accepted"),(155,"accepted"),(255,"held"),(100,"accepted"),(None,"accepted")],
        ):
            with self.subTest(values=values),self.assertRaises(AssertionError):
                swipe.select(synthetic(self.root,values),0)

    def test_rejects_missing_held_and_settled(self):
        for values in (
            [(None,"held"),(205,"accepted"),(155,"accepted"),(100,"accepted"),(None,"accepted")],
            [(255,"held"),(205,"accepted"),(155,"accepted"),(100,"accepted"),(100,"accepted")],
        ):
            with self.subTest(values=values),self.assertRaises(AssertionError):
                swipe.select(synthetic(self.root,values),0)

    def test_charges_native_callback_latency_against_timing_bound(self):
        frames=synthetic(self.root)
        with self.assertRaisesRegex(AssertionError,"500ms"):
            swipe.select(frames,450)
        with self.assertRaisesRegex(AssertionError,"callback"):
            swipe.select(frames,501)
        delayed=[swipe.Frame(f.at*5,f.path,f.marker,f.blue,f.yellow,f.mixed,f.mixed_blue,f.total) for f in frames]
        with self.assertRaisesRegex(AssertionError,"500ms"):
            swipe.select(delayed,0)

    def test_handshake_requires_exact_order_and_callback_time(self):
        trace=io.StringIO("irrelevant\nreal-release host phase=held direction=right\n"
                          "real-release host phase=accepted direction=right callbackMs=25\n")
        self.assertIsNone(swipe.wait_event(trace,"right","held",1))
        self.assertEqual(swipe.wait_event(trace,"right","accepted",1),25)
        for line in ("real-release host phase=held direction=left\n",
                     "real-release host phase=accepted direction=right\n"):
            with self.assertRaises(AssertionError):
                swipe.wait_event(io.StringIO(line),"right","accepted",1)

    def test_host_recorder_requires_console_ack(self):
        with patch.object(swipe,"adb",return_value=b"KO: not recording\n"):
            with self.assertRaisesRegex(AssertionError,"not acknowledged"):
                swipe.console("start")
        with patch.object(swipe,"adb",return_value=b"OK\n"):
            swipe.console("stop")

    def test_watcher_stops_on_failed_or_missing_phase(self):
        trace=self.root/"trace"
        trace.write_text("real-release host phase=held direction=right\n")
        commands=[]
        def record(*args):
            commands.append(args)
        with patch.object(swipe,"adb",return_value=b""),patch.object(swipe,"console",side_effect=record),\
             patch.object(swipe,"ack") as ack,patch.object(swipe,"wait_event",side_effect=[None,AssertionError("missing")]),\
             patch.object(swipe.time,"sleep"):
            with self.assertRaisesRegex(AssertionError,"missing"):
                swipe.watch(trace,self.root/"recordings")
        self.assertEqual([x[0] for x in commands],["start","stop"])
        self.assertEqual(commands[0][1:5],("--size","540x1200","--time-limit",str(swipe.RECORD_LIMIT)))
        ack.assert_any_call("right","ready","READY")
        ack.assert_any_call("right","result","FAIL")

    def test_watcher_captures_host_endpoint_before_pass_for_both_directions(self):
        trace=self.root/"trace"
        trace.touch()
        frames=synthetic(self.root)
        events=[]
        def wait(stream,direction,phase,seconds):
            events.append((direction,phase))
            return 25 if phase=="accepted" else None
        def console(*args): events.append((args[0],))
        def decode(*args, **kwargs):
            events.append(("decode",))
            return frames
        def ack(direction,phase,value): events.append((direction,phase,value))
        with patch.object(swipe,"adb",return_value=b""),patch.object(swipe,"console",side_effect=console),\
             patch.object(swipe,"ack",side_effect=ack),patch.object(swipe,"wait_event",side_effect=wait),\
             patch.object(swipe,"decode",side_effect=decode),patch.object(swipe,"emit_compact") as emit,\
             patch.object(swipe.time,"sleep"):
            swipe.watch(trace,self.root/"recordings")
        self.assertEqual(events,[event for direction in ("right","left") for event in (
            (direction,"held"),("start",),(direction,"ready","READY"),
            (direction,"accepted"),("stop",),("decode",),(direction,"result","PASS"))])
        self.assertEqual(emit.call_count,10)
        for direction in ("RIGHT","LEFT"):
            matches = [call for call in emit.call_args_list
                       if call.args[0] == f"SPC_REAL_RELEASE_{direction}_SETTLED"]
            self.assertEqual(len(matches),1)
            self.assertEqual(matches[0].args[1],frames[-1].path.read_bytes())

    def test_missing_accepted_event_does_not_discard_recorded_frames(self):
        trace=self.root/"trace"
        trace.write_text("real-release host phase=held direction=right\n")
        frames=synthetic(self.root)
        recordings=self.root/"recordings"
        recordings.mkdir()
        (recordings/"right.webm").write_bytes(b"diagnostic recording")
        with patch.object(swipe,"adb",return_value=b""),patch.object(swipe,"console") as console,\
             patch.object(swipe,"ack") as ack,patch.object(swipe,"wait_event",side_effect=[None,AssertionError("missing")]),\
             patch.object(swipe,"decode",return_value=frames) as decode,patch.object(swipe,"diagnostics") as diag,\
             patch.object(swipe,"emit_compact") as emit,patch.object(swipe.time,"sleep"):
            with self.assertRaisesRegex(AssertionError,"missing"):
                swipe.watch(trace,recordings)
        self.assertEqual([x.args[0] for x in console.call_args_list],["start","stop"])
        decode.assert_called_once_with(recordings/"right.webm",recordings/"right", expected_size=swipe.CAPTURE_SIZE)
        diag.assert_called_once_with("right",frames)
        emit.assert_not_called()
        ack.assert_any_call("right","result","FAIL")
        self.assertNotIn("PASS",[call.args[-1] for call in ack.call_args_list])


def verify_codec():
    with tempfile.TemporaryDirectory() as name:
        root=Path(name)
        frames=synthetic(root)
        video=root/"synthetic.webm"
        subprocess.run(["ffmpeg","-nostdin","-hide_banner","-loglevel","error","-framerate","20",
                        "-i",str(root/"fixture-%04d.png"),"-vf","scale=540:1200","-c:v","libvpx","-threads","2","-pix_fmt","yuv420p",
                        str(video)],check=True,timeout=30)
        decoded=swipe.decode(video,root/"decoded",expected_size=swipe.CAPTURE_SIZE)
        assert len(decoded)==len(frames), "Original frame identity lost in codec chain"
        chosen=swipe.select(decoded,30)
        print("SWIPE_CODEC_PREFLIGHT_PASS",",".join(swipe.describe(f) for f in chosen))


if __name__=="__main__":
    if sys.argv[1:]==["--verify-codec"]:
        verify_codec()
    else:
        unittest.main()
