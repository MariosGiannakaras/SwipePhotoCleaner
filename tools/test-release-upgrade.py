#!/usr/bin/env python3
"""Host regressions for the release-upgrade stage boundary (no SDK/APK required)."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

TOOLS = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("abi", TOOLS / "check-release-upgrade-abi.py")
abi = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(abi)
STAGE = "RELEASE_UPGRADE_STAGE_PASS version=27 schema=20 fixture=committed"
VERIFY = "RELEASE_UPGRADE_VERIFY_PASS version=28 fixture=preserved"
FINAL = "RELEASE_INSTALL_UPGRADE_PASS"
PACKAGE = "com.marios.swipephotocleaner"
LISTING = f"""Classfile test
Constant pool:
   #1 = Class              #2             // {abi.CLASS}
   #3 = Class              #4             // android/content/Context
   #5 = Class              #6             // java/lang/Object
   #7 = Class              #8             // "[Ljava/lang/String;"
{{
  public void {abi.METHOD}() throws java.lang.Exception;
    descriptor: ()V
    flags: (0x0001) ACC_PUBLIC
    RuntimeVisibleAnnotations:
      0: #10()
        org.junit.Test
}}
"""


class AbiTest(unittest.TestCase):
    def test_java_platform_only(self):
        self.assertEqual(4, abi.check_listing(LISTING))

    def test_forbidden_class_or_descriptor(self):
        for name in ("kotlinx/coroutines/BuildersKt", "kotlin/Metadata",
                     "androidx/room/Room", "androidx/sqlite/db/SupportSQLiteDatabase",
                     "com/marios/swipephotocleaner/data/AppDatabase"):
            with self.subTest(name=name):
                with self.assertRaises(ValueError):
                    abi.check_listing(LISTING.replace("android/content/Context", name))
                with self.assertRaises(ValueError):
                    abi.check_listing(LISTING.replace("Constant pool:", "Constant pool:\n #9 = Utf8 L" + name + ";"))

    def test_wrong_or_missing_junit_method(self):
        for x in (LISTING.replace("org.junit.Test", "org.junit.Ignore"),
                  LISTING.replace("descriptor: ()V", "descriptor: ()I"),
                  LISTING.replace("ACC_PUBLIC", "ACC_PUBLIC, ACC_STATIC"),
                  LISTING.replace(abi.METHOD, "wrong")):
            with self.subTest(x=x), self.assertRaises(ValueError):
                abi.check_listing(x)

    def test_exact_java_variant_and_ambiguity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaises(ValueError):
                abi.locate(root)
            path = root / "intermediates/javac/debugAndroidTest/compileDebugAndroidTestJavaWithJavac/classes" / (abi.CLASS + ".class")
            path.parent.mkdir(parents=True)
            path.touch()
            self.assertEqual(path, abi.locate(root))
            unrelated = root / "intermediates/javac/debug/compileDebugJavaWithJavac/classes" / (abi.CLASS + ".class")
            unrelated.parent.mkdir(parents=True)
            unrelated.touch()
            self.assertEqual(path, abi.locate(root))
            other = root / "duplicate/javac/debugAndroidTest/classes" / (abi.CLASS + ".class")
            other.parent.mkdir(parents=True)
            other.touch()
            with self.assertRaises(ValueError):
                abi.locate(root)


ADB = r'''#!/usr/bin/env python3
import json
import os
from pathlib import Path
import sys
args = sys.argv[1:]
mode = os.environ["MODE"]
events, state = Path(os.environ["EVENTS"]), Path(os.environ["STATE"])
with events.open("a") as f:
    f.write(json.dumps(args) + "\n")
s = json.loads(state.read_text()) if state.exists() else {"version": 0, "phase": "", "launches": 0, "stopped": False}
stage = "RELEASE_UPGRADE_STAGE_PASS version=27 schema=20 fixture=committed"
verify = "RELEASE_UPGRADE_VERIFY_PASS version=28 fixture=preserved"
def save():
    state.write_text(json.dumps(s))
if args == ["shell", "getprop", "ro.build.version.sdk"]:
    print("35" if mode == "sdk" else "37")
elif args[0] == "install":
    name = Path(args[-1]).name
    if name == "SwipePhotoCleaner-0.1.26.apk" and len(args) == 2:
        s["version"] = 27 if mode != "wrong-baseline" else 26
    elif name == "instrumentation.apk" and len(args) == 2:
        pass
    elif name == "SwipePhotoCleaner-0.1.27.apk" and args[1] == "-r":
        assert s["phase"] == "stage" and s["stopped"]
        if mode == "install":
            sys.exit(1)
        s["version"] = 28 if mode != "wrong-candidate" else 27
        s["stopped"] = False
    else:
        sys.exit(92)
    save()
    print("Success")
elif args[:3] == ["shell", "pm", "grant"]:
    assert s["version"] == 27
elif args[:3] == ["shell", "dumpsys", "package"]:
    print(f"versionCode={s['version']} minSdk=30")
elif args[:4] == ["shell", "am", "start", "-W"]:
    s["launches"] += 1
    save()
    print("Status: error" if mode == "launch" or (mode == "final-launch" and s["launches"] == 3) else "Status: ok")
elif args[:3] == ["shell", "uiautomator", "dump"]:
    print("UI hierarchy dumped")
elif args[:2] == ["shell", "cat"]:
    if ((mode == "legacy-not-ready" and s["launches"] == 1) or
        (mode == "candidate-not-ready" and s["launches"] == 2) or
        (mode == "final-not-ready" and s["launches"] == 3)):
        print('<node text="Loading saved decisions..."/>')
    else:
        heading = "Folder sorting"
        print(f'<node text="SwipePhotoCleaner"/><node text="{heading}"/>')
elif args[:2] == ["shell", "pidof"]:
    print("123")
elif args[:4] == ["shell", "am", "instrument", "-w"]:
    phase = args[args.index("spc_release_upgrade") + 1]
    expected = ("ReleaseUpgradeLegacyStageTest#stageLegacyPairAndPendingPhoto"
                if phase == "stage" else "ReleaseUpgradeDeviceTest#signedUpgradePreservesPairAndPendingPhoto")
    assert args[args.index("class") + 1].endswith(expected)
    assert s["version"] == (27 if phase == "stage" else 28)
    s["phase"] = phase
    save()
    if mode == phase + "-transport":
        sys.exit(1)
    if mode == phase + "-junit":
        print("java.lang.NoSuchMethodError: runBlockingK$default\nFAILURES!!!")
    elif mode == phase + "-false-ok":
        print("OK (1 test)\nFAILURES!!!")
    else:
        print("OK (1 test)")
elif args[0] == "logcat":
    phase = s["phase"]
    if mode == phase + "-logcat":
        sys.exit(1)
    if mode != "stage-marker":
        print(stage)
    if mode == "stage-duplicate":
        print(stage)
    if phase == "verify" and mode != "verify-marker":
        print(verify)
elif args[:3] == ["shell", "am", "force-stop"]:
    s["stopped"] = True
    save()
elif args[0] == "shell" and args[1].startswith("pidof '"):
    assert s["stopped"]
    if mode == "stop-transport":
        sys.exit(1)
    if mode == "running":
        print("123")
else:
    sys.exit(93)
'''


class ShellChainTest(unittest.TestCase):
    def run_chain(self, mode):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            bin_dir = root / "bin"
            bin_dir.mkdir()
            for name, script in (("adb", ADB), ("sleep", "#!/bin/sh\nexit 0\n")):
                path = bin_dir / name
                path.write_text(script)
                path.chmod(0o755)
            events = root / "events.jsonl"
            env = dict(os.environ, RUNNER_TEMP=tmp, MODE=mode,
                       PATH=str(bin_dir) + ":" + os.environ["PATH"],
                       EVENTS=str(events), STATE=str(root / "state.json"))
            run = subprocess.run(["bash", str(TOOLS / "verify-release-upgrade.sh")],
                                 env=env, capture_output=True, text=True, timeout=20)
            calls = [json.loads(line) for line in events.read_text().splitlines()]
            return run, calls

    @staticmethod
    def candidate_install(calls):
        return any(c[:2] == ["install", "-r"] for c in calls)

    @staticmethod
    def verify_called(calls):
        return any("spc_release_upgrade" in c and "verify" in c for c in calls)

    def test_exact_signed_upgrade_order(self):
        run, calls = self.run_chain("ok")
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertIn(FINAL + " actual distributed signed version 27 -> 28", run.stdout)
        self.assertEqual([line for line in run.stdout.splitlines() if line.startswith("RELEASE_HOME_READY ")],
                         ["RELEASE_HOME_READY version=27 launch=1",
                          "RELEASE_HOME_READY version=28 launch=2",
                          "RELEASE_HOME_READY version=28 launch=3"])
        self.assertTrue(self.candidate_install(calls))
        self.assertTrue(self.verify_called(calls))
        stage = next(i for i,c in enumerate(calls) if "spc_release_upgrade" in c and "stage" in c)
        check = next(i for i,c in enumerate(calls) if c[0] == "logcat")
        stop = next(i for i,c in enumerate(calls) if c[:3] == ["shell","am","force-stop"])
        upgrade = next(i for i,c in enumerate(calls) if c[:2] == ["install","-r"])
        verify = next(i for i,c in enumerate(calls) if "spc_release_upgrade" in c and "verify" in c)
        self.assertLess(stage, check)
        self.assertLess(check, stop)
        self.assertLess(stop, upgrade)
        self.assertLess(upgrade, verify)
        self.assertEqual(sum(c[:4] == ["shell","am","start","-W"] for c in calls), 3)
        self.assertFalse(any("uninstall" in c or "clear" in c for c in calls))

    def test_stage_failure_stops_before_install(self):
        for mode in ("sdk","wrong-baseline","launch","legacy-not-ready","stage-transport","stage-junit",
                     "stage-false-ok","stage-marker","stage-duplicate","stage-logcat","stop-transport","running"):
            with self.subTest(mode=mode):
                run,calls = self.run_chain(mode)
                self.assertNotEqual(run.returncode, 0, run.stdout + run.stderr)
                self.assertNotIn(FINAL, run.stdout)
                self.assertFalse(self.candidate_install(calls))
                self.assertFalse(self.verify_called(calls))

    def test_upgrade_failure_stops_before_verify(self):
        for mode in ("install","wrong-candidate","candidate-not-ready"):
            with self.subTest(mode=mode):
                run,calls = self.run_chain(mode)
                self.assertNotEqual(run.returncode, 0)
                self.assertNotIn(FINAL, run.stdout)
                self.assertTrue(self.candidate_install(calls))
                self.assertFalse(self.verify_called(calls))

    def test_verify_failure_blocks_release_marker(self):
        for mode in ("verify-transport","verify-junit","verify-false-ok",
                     "verify-marker","verify-logcat","final-launch","final-not-ready"):
            with self.subTest(mode=mode):
                run,calls = self.run_chain(mode)
                self.assertNotEqual(run.returncode, 0)
                self.assertNotIn(FINAL, run.stdout)
                self.assertTrue(self.candidate_install(calls))
                self.assertTrue(self.verify_called(calls))


if __name__ == "__main__":
    unittest.main(verbosity=2)
