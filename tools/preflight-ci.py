#!/usr/bin/env python3
"""Local pre-CI checks. No CI dispatch, emulator, packaging or signing."""
import argparse
import ast
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

# Avoid local cache files changing a clean candidate.
sys.dont_write_bytecode = True
os.environ["PYTHONDONTWRITEBYTECODE"] = "1"

from connected_test_plan import LANES, screen_shard, source_inventory, test_shard

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "tools"
HOST = (
    "test-android-sdk-install.py", "test-summarize-ci-evidence.py",
    "test-prepare-robolectric-sdk.py", "test-connected-test-plan.py",
    "test-audit-gate.py", "test-live-consent-harness.py",
    "test-force-stop-harness.py", "test-release-manifest.py",
    "test-release-signer.py", "test-release-upgrade.py",
    "test-d24-owned-trace.py", "test-d24-instrumentation.py",
    "test-d24-owned-journal-host.py", "test-d24-recovery-host.py",
    "test-d24-hidden-owner-probe.py", "test-d24-batch-kill-host.py",
    "test-compact-visual-evidence.py", "test-photo-viewport.py",
    "test-capture-photo-viewport.py", "test-emulator-display.py",
    "test-launch-motion.py", "test-swipe-motion.py",
)


def contracts():
    workflow = (ROOT / ".github/workflows/screenshots.yml").read_text(encoding="utf-8")
    counts = re.findall(r"summarize-ci-evidence\.py jvm .*?--expected-tests (\d+)\b", workflow)
    jvm = source_inventory(ROOT / "app/src/test/java", exclude_classes=set())
    if counts != [str(len(jvm))]:
        raise ValueError(f"JVM source/workflow count mismatch: {len(jvm)} vs {counts}")
    native = source_inventory(ROOT / "app/src/androidTest/java")
    shards = [test_shard(native, lane) for lane in LANES]
    if sum(map(len, shards)) != len(native) or set.union(*shards) != native:
        raise ValueError("Incomplete or overlapping native test shards")
    node = ast.parse((TOOLS / "log-m07-device-screens.py").read_text(encoding="utf-8"))
    screens = next(ast.literal_eval(item.value) for item in node.body
                   if isinstance(item, ast.Assign) and
                   any(isinstance(t, ast.Name) and t.id == "SCREEN_IDS" for t in item.targets))
    frames = [screen_shard(screens, lane) for lane in LANES]
    if sum(map(len, frames)) != len(screens) or set().union(*frames) != set(screens):
        raise ValueError("Incomplete or overlapping visual shards")
    build = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    codes = re.findall(r"(?m)^\s*versionCode\s*=\s*(\d+)\s*$", build)
    versions = re.findall(r'(?m)^\s*versionName\s*=\s*"([^"]+)"\s*$', build)
    if len(codes) != 1 or len(versions) != 1:
        raise ValueError("Missing or ambiguous app version")
    manifest = f"--code {codes[0]} --version {versions[0]} "
    if manifest not in workflow:
        raise ValueError("App/workflow manifest version mismatch")
    print(f"CONTRACTS_PASS jvm={len(jvm)} native={list(map(len, shards))} "
          f"screens={list(map(len, frames))}", flush=True)
    return len(jvm), codes[0], versions[0]


def run(label, argv, timeout=900):
    print(f"START {label}: {argv}", flush=True)
    try:
        rc = subprocess.run(argv, cwd=ROOT, timeout=timeout, check=False).returncode
    except (OSError, subprocess.TimeoutExpired) as error:
        print(f"FAIL {label}: {error}", flush=True)
        return False
    print(f"{'PASS' if rc == 0 else 'FAIL'} {label} exit={rc}", flush=True)
    return rc == 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--host-only", action="store_true")
    mode.add_argument("--full", action="store_true")
    args = parser.parse_args()
    failed = []
    try:
        head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
        tracked = subprocess.check_output(
            ["git", "status", "--porcelain", "--untracked-files=normal"], cwd=ROOT, text=True)
        if tracked.strip():
            print("FAIL checkout not clean; commit intended source before final preflight", flush=True)
            return 1
        print(f"PREFLIGHT_SOURCE={head} PYTHON={sys.version.split()[0]}", flush=True)
        jvm_count, code, version = contracts()
    except (OSError, ValueError, StopIteration, SyntaxError, subprocess.CalledProcessError) as error:
        print(f"FAIL source contracts: {error}", flush=True)
        return 1
    for path in sorted(TOOLS.glob("*.py")):
        try:
            compile(path.read_bytes(), str(path), "exec")
        except (OSError, SyntaxError) as error:
            failed.append(path.name)
            print(f"FAIL Python syntax {path.name}: {error}", flush=True)
    commands = [(f"shell:{p.name}", ["bash", "-n", str(p)])
                for p in sorted(TOOLS.glob("*.sh"))]
    commands.append(("emulator-shell", [sys.executable, "tools/check-emulator-shell.py"]))
    commands.extend((name, [sys.executable, str(TOOLS / name)]) for name in HOST)
    for label, argv in commands:
        if not run(label, argv):
            failed.append(label)
    print("ANDROID_RUNTIME=NOT_RUN VISUAL_REVIEW=NOT_RUN RELEASE=NOT_RUN", flush=True)
    if failed or args.host_only:
        print(f"HOST={'FAIL' if failed else 'PASS'} COMPILE=NOT_RUN JVM=NOT_RUN failures={failed}", flush=True)
        return int(bool(failed))
    print("HOST=PASS", flush=True)
    stages = [
        ("protobuf", ["bash", "tools/prepare-protobuf.sh"]),
        ("test-runtime", ["gradle", "-I", "tools/d24-android-test-runtime.init.gradle",
                          ":app:prepareD24AndroidTestRuntime", "--refresh-dependencies",
                          "--no-configuration-cache", "--no-daemon", "--max-workers=2",
                          "--console=plain", "--info", "--stacktrace"]),
        ("compile-lint", ["gradle", ":app:prepareDebugSimilarityModel", ":m06fixture:compileDebugKotlin",
                         ":app:compileDebugKotlin", ":app:compileDebugUnitTestKotlin",
                         ":app:compileDebugAndroidTestKotlin", ":app:lintDebug",
                         ":app:processReleaseManifestForPackage", "--no-daemon", "--stacktrace"]),
        ("merged-manifest", [sys.executable, "tools/verify-release-manifest.py",
                            "--merged-dir", "app/build/intermediates", "--code", code,
                            "--version", version, "--merger-report",
                            "app/build/outputs/logs/manifest-merger-release-report.txt"]),
        ("compiled-signatures", [sys.executable, "tools/check-android-test-signatures.py"]),
        ("robolectric-sdk", ["bash", "tools/prepare-robolectric-sdk.sh"]),
        ("jvm-tests", ["gradle", ":app:testDebugUnitTest", "--no-daemon", "--stacktrace"]),
    ]
    for label, argv in stages:
        if not run(label, argv, timeout=1800):
            print("FULL_PREFLIGHT=FAIL; later dependent stages NOT_RUN", flush=True)
            return 1
    with tempfile.TemporaryDirectory() as directory:
        if not run("jvm-report", [sys.executable, "tools/summarize-ci-evidence.py", "jvm",
                                  "--sources", "app/src/test/java", "--expected-tests", str(jvm_count),
                                  "--reports", "app/build/test-results/testDebugUnitTest",
                                  "--output", str(Path(directory) / "evidence.txt")]):
            return 1
    print("FULL_PREFLIGHT=PASS (local host/compile/JVM only; native/release gates remain)", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
