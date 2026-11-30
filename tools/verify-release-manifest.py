#!/usr/bin/env python3
"""Validate actual merged/packaged Android manifest XML, not aapt prose."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"
APP_ID = "com.marios.swipephotocleaner"
FORBIDDEN = {"android.permission.INTERNET", "android.permission.MANAGE_EXTERNAL_STORAGE"}


def inspect(xml: str, code: str, name: str, debug: bool) -> list[str]:
    try:
        root = ET.fromstring(xml)
    except ET.ParseError as exc:
        raise ValueError(f"Not valid manifest XML: {exc}") from exc
    if root.tag != "manifest":
        raise ValueError("Expected manifest root element")
    apps = root.findall("application")
    if len(apps) != 1:
        raise ValueError("Expected exactly one application element")
    actual = (root.get("package"), root.get(ANDROID + "versionCode"),
              root.get(ANDROID + "versionName"))
    print(f"MANIFEST_IDENTITY package={actual[0]} code={actual[1]} version={actual[2]}")
    if actual != (APP_ID, code, name):
        raise ValueError(f"Manifest identity/version mismatch; expected {APP_ID} {code} {name}")
    raw_debug = apps[0].get(ANDROID + "debuggable", "false")
    print(f"MANIFEST_DEBUGGABLE value={raw_debug}")
    if raw_debug != ("true" if debug else "false"):
        raise ValueError(f"Unexpected debuggable flag; expected {str(debug).lower()}")
    # v0.1.5+ excludes automated app-data backup/transfer. Preserve the
    # historical manifest check for previously distributed upgrade baselines.
    if int(code) >= 6:
        if apps[0].get(ANDROID + "allowBackup") != "false":
            raise ValueError("Automatic backup must be disabled")
        if apps[0].get(ANDROID + "fullBackupContent") != "false":
            raise ValueError("Legacy backup must be disabled")
        if apps[0].get(ANDROID + "dataExtractionRules") != "@xml/data_extraction_rules":
            raise ValueError("Explicit data extraction rules missing")
    permissions = []
    for node in root:
        if node.tag.startswith("uses-permission"):
            permission = node.get(ANDROID + "name")
            if not permission:
                raise ValueError("Permission element missing android:name")
            # Never treat an unapplied source-level merger marker as proof
            # that a forbidden permission is absent from a packaged manifest.
            if node.get(TOOLS + "node") is not None:
                raise ValueError("Unresolved manifest-merger marker in final manifest")
            permissions.append(permission)
    print("MANIFEST_PERMISSIONS " + ",".join(sorted(set(permissions))))
    forbidden = FORBIDDEN.intersection(permissions)
    if forbidden:
        raise ValueError("Forbidden permission(s) in actual manifest: " + ", ".join(sorted(forbidden)))
    if "android.permission.READ_MEDIA_IMAGES" not in permissions:
        raise ValueError("Required gallery image permission missing")
    return permissions


def merged_manifest(directory: Path) -> Path:
    manifests = sorted(directory.rglob("AndroidManifest.xml"))
    candidates = [path for path in manifests if
                  "processReleaseManifestForPackage" in path.parts or
                  ("packaged_manifests" in path.parts and "release" in path.parts)]
    if len(candidates) != 1:
        raise ValueError(f"Expected one final packaged release manifest under {directory}; "
                         f"candidates={candidates}; discovered={manifests[:20]}")
    return candidates[0]


def print_merger_provenance(path: Path) -> None:
    if not path.is_file():
        print(f"MANIFEST_MERGER_REPORT_UNAVAILABLE {path}")
        return
    lines = path.read_text(encoding="utf-8", errors="replace").splitlines()
    # Include the entry and its source/removal lines, not the enormous report.
    indexes = set()
    for i, line in enumerate(lines):
        if any(permission in line for permission in FORBIDDEN):
            indexes.update(range(max(0, i - 1), min(len(lines), i + 8)))
    if not indexes:
        print("MANIFEST_MERGER_FORBIDDEN_NO_RECORD")
    for i in sorted(indexes):
        print("MANIFEST_MERGER " + lines[i])


def main() -> int:
    p = argparse.ArgumentParser()
    source = p.add_mutually_exclusive_group(required=True)
    source.add_argument("--apk", type=Path)
    source.add_argument("--merged-dir", type=Path)
    p.add_argument("--code", required=True)
    p.add_argument("--version", required=True)
    p.add_argument("--debug", action="store_true")
    p.add_argument("--merger-report", type=Path)
    args = p.parse_args()
    try:
        if args.merger_report:
            print_merger_provenance(args.merger_report)
        if args.apk:
            sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
            if not sdk:
                raise ValueError("Missing Android SDK location")
            analyzer = Path(sdk) / "cmdline-tools/22.0/bin/apkanalyzer"
            if not analyzer.is_file() or not os.access(analyzer, os.X_OK):
                raise ValueError(f"Missing executable APK Analyzer: {analyzer}")
            if not args.apk.is_file():
                raise ValueError(f"Missing APK: {args.apk}")
            result = subprocess.run([str(analyzer), "manifest", "print", str(args.apk)],
                                    text=True, capture_output=True, timeout=60)
            if result.returncode:
                raise ValueError(f"APK Analyzer failed ({result.returncode}): {result.stderr[:1000]}")
            xml = result.stdout
            label = args.apk.name
        else:
            path = merged_manifest(args.merged_dir)
            print(f"MANIFEST_PATH {path}")
            xml = path.read_text(encoding="utf-8")
            label = "merged-release"
        inspect(xml, args.code, args.version, args.debug)
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        print(f"::error::Manifest verification failed: {exc}", file=sys.stderr)
        return 1
    print(f"RELEASE_MANIFEST_PASS artifact={label} version={args.version} code={args.code} debug={str(args.debug).lower()}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
