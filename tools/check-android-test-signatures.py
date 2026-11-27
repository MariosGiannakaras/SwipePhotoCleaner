#!/usr/bin/env python3
"""Reject invalid JUnit4 test method signatures before starting the emulator."""
import argparse
import re
import shutil
import subprocess
from pathlib import Path


def check(sources: Path, classes: Path | None, build: Path = Path("app/build")) -> int:
    javap = ["javap"] if shutil.which("javap") else [
        "java", "-m", "jdk.jdeps/com.sun.tools.javap.Main"
    ]
    errors = []
    total = 0
    test_sources = sorted(sources.rglob("*Test.kt")) if sources.is_dir() else []
    if not test_sources:
        raise SystemExit(f"No instrumentation test sources found: {sources}")
    for source in test_sources:
        expected = len(re.findall(r"(?m)^\s*@Test\b", source.read_text()))
        if not expected:
            continue
        relative_class = source.relative_to(sources).with_suffix(".class")
        if classes is not None:
            matches = [classes / relative_class] if (classes / relative_class).is_file() else []
        else:
            # AGP 9 built-in Kotlin changes the intermediate output layout.
            # Discover only the debugAndroidTest Kotlin compiler output,
            # not dex/unpacked APKs or a different build variant's classes.
            matches = [
                candidate for candidate in build.rglob(relative_class.name)
                if candidate.as_posix().endswith("/" + relative_class.as_posix())
                and "debugAndroidTest" in candidate.parts
                and ("kotlin-classes" in candidate.parts
                     or "compileDebugAndroidTestKotlin" in candidate.parts
                     or "built_in_kotlinc" in candidate.parts)
            ]
        if len(matches) != 1:
            errors.append(f"Expected exactly one compiled test class: {relative_class}; found {matches}")
            continue
        class_file = matches[0]
        listing = subprocess.run(javap + ["-p", "-v", str(class_file)],
                                 check=True, text=True, capture_output=True).stdout
        # javap lists class members at two-space indentation; method
        # descriptors, flags, and RuntimeVisibleAnnotations are nested.
        body = listing.split("\n{", 1)[1].split("\n}", 1)[0]
        members = re.split(r"(?m)(?=^  \S)", body)
        discovered = 0
        for member in members:
            if not re.search(r"(?m)^\s+org\.junit\.Test(?:\(|$)", member):
                continue
            discovered += 1
            descriptor = re.search(r"(?m)^\s+descriptor: (.+)$", member)
            flags = re.search(r"(?m)^\s+flags: (.+)$", member)
            if not (descriptor and descriptor.group(1) == "()V" and flags
                    and "ACC_PUBLIC" in flags.group(1)
                    and "ACC_STATIC" not in flags.group(1)):
                errors.append(f"{source.name}: {member.strip().splitlines()[0]} "
                              "must be public, non-static, parameterless and void")
        if discovered != expected:
            errors.append(f"{source.name}: source @Test count={expected}, "
                          f"compiled annotations={discovered}")
        total += discovered
    if errors:
        raise SystemExit("\n".join(errors))
    if total == 0:
        raise SystemExit("No compiled JUnit4 @Test methods checked")
    print(f"ANDROID_TEST_SIGNATURES_PASS methods={total}")
    return total


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--sources", type=Path, default=Path("app/src/androidTest/java"))
    parser.add_argument("--classes", type=Path, help="Explicit compiler output directory")
    parser.add_argument("--build", type=Path, default=Path("app/build"))
    args = parser.parse_args()
    check(args.sources, args.classes, args.build)
