#!/usr/bin/env python3
"""Fail before signing if the legacy pre-upgrade Java test links candidate ABI."""
import argparse
from pathlib import Path
import re
import shutil
import subprocess

CLASS = "com/marios/swipephotocleaner/data/ReleaseUpgradeLegacyStageTest"
METHOD = "stageLegacyPairAndPendingPhoto"
ALLOWED = ("java/", "android/", "androidx/test/", "org/junit/")


def check_listing(listing: str) -> int:
    # Every referenced class (including method owners and catch types) is
    # represented in javap's constant pool. Reject unfamiliar library/app ABI.
    refs = re.findall(r"(?m)^\s*#\d+\s+=\s+Class\s+#\d+\s+//\s+([^\r\n]+)$", listing)
    if not refs or CLASS not in refs:
        raise ValueError("Missing class constant pool or wrong legacy stage class")
    for name in refs:
        name = name.strip('"').lstrip("[")
        if name.startswith("L") and name.endswith(";"):
            name = name[1:-1]
        if re.fullmatch("[BCDFIJSZ]", name):  # primitive array
            continue
        if name != CLASS and not name.startswith(ALLOWED):
            raise ValueError("Legacy stage links non-platform candidate ABI: " + name)
    # Also reject forbidden names in descriptor-only references (not necessarily
    # emitted as separate CONSTANT_Class entries).
    descriptors = set(re.findall(r"L([A-Za-z0-9_$/]+);", listing))
    for name in descriptors:
        if name != CLASS and not name.startswith(ALLOWED):
            raise ValueError("Legacy stage links non-platform descriptor ABI: " + name)
    if re.search(r"(?:kotlinx?/|androidx/room/|androidx/sqlite/)", listing):
        raise ValueError("Legacy stage contains Kotlin/coroutine/Room ABI")
    try:
        body = listing.split("\n{", 1)[1].split("\n}", 1)[0]
    except IndexError as exc:
        raise ValueError("Missing javap class body") from exc
    annotated = [member for member in re.split(r"(?m)(?=^  \S)", body)
                 if re.search(r"(?m)^\s+org\.junit\.Test(?:\(|$)", member)]
    if len(annotated) != 1:
        raise ValueError("Expected exactly one legacy JUnit4 method")
    member = annotated[0]
    if (not re.search(r"(?m)^  public void " + METHOD + r"\(\)", member)
            or not re.search(r"(?m)^\s+descriptor: \(\)V$", member)
            or "ACC_STATIC" in member):
        raise ValueError("Legacy stage must be public void instance JUnit4 method")
    return len(refs)


def locate(build: Path) -> Path:
    relative = CLASS + ".class"
    matches = [p for p in build.rglob("ReleaseUpgradeLegacyStageTest.class")
               if p.as_posix().endswith("/" + relative)
               and "debugAndroidTest" in p.parts
               and ("javac" in p.parts or "compileDebugAndroidTestJavaWithJavac" in p.parts)]
    if len(matches) != 1:
        raise ValueError(f"Expected one compiled debugAndroidTest Java stage, found {matches}")
    return matches[0]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, default=Path("app/build"))
    args = parser.parse_args()
    try:
        path = locate(args.build)
        javap = ["javap"] if shutil.which("javap") else ["java", "-m", "jdk.jdeps/com.sun.tools.javap.Main"]
        listing = subprocess.run(javap + ["-p", "-v", str(path)], check=True,
                                 text=True, capture_output=True, timeout=30).stdout
        count = check_listing(listing)
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        raise SystemExit(f"RELEASE_LEGACY_ABI_FAIL {exc}") from exc
    print(f"RELEASE_LEGACY_ABI_PASS class={path} references={count} method={METHOD}")


if __name__ == "__main__":
    main()
