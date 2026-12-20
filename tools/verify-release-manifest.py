#!/usr/bin/env python3
"""Validate actual merged/packaged Android manifest XML, not aapt prose."""
import argparse
import os
import re
from pathlib import Path
import subprocess
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"
APP_ID = "com.marios.swipephotocleaner"
FORBIDDEN = {"android.permission.INTERNET"}
ALL_FILES = "android.permission.MANAGE_EXTERNAL_STORAGE"
ALL_FILES_FIRST_CODE = 27
OWNER_METADATA = "com.android.providers.media.permission.ACCESS_MEDIA_OWNER_PACKAGE_NAME"
FIXTURE_AUTHORITY = APP_ID + ".m06fixture"
CONSENT_PROBE = APP_ID + ".testsupport.ConsentProbeActivity"


BACKUP_DOMAINS = {"root", "file", "database", "sharedpref", "external", "device_root",
                  "device_file", "device_database", "device_sharedpref"}


def inspect(xml: str, code: str, name: str, debug: bool,
            *, binary_backup_verified: bool = False) -> list[str]:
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
        if not binary_backup_verified and apps[0].get(ANDROID + "dataExtractionRules") != "@xml/data_extraction_rules":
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
    if int(code) < ALL_FILES_FIRST_CODE and ALL_FILES in permissions:
        forbidden.add(ALL_FILES)
    if forbidden:
        raise ValueError("Forbidden permission(s) in actual manifest: " + ", ".join(sorted(forbidden)))
    if int(code) >= ALL_FILES_FIRST_CODE:
        all_files_nodes = [node for node in root if node.tag.startswith("uses-permission")
                           and node.get(ANDROID + "name") == ALL_FILES]
        if len(all_files_nodes) != 1 or all_files_nodes[0].tag != "uses-permission" or \
                all_files_nodes[0].attrib != {ANDROID + "name": ALL_FILES}:
            raise ValueError("Expected one ordinary all-files special permission declaration")
    if "android.permission.READ_MEDIA_IMAGES" not in permissions:
        raise ValueError("Required gallery image permission missing")
    if int(code) >= 22:
        owner_nodes = [node for node in root if node.tag.startswith("uses-permission")
                       and node.get(ANDROID + "name") == OWNER_METADATA]
        if len(owner_nodes) != 1 or owner_nodes[0].tag != "uses-permission" or \
                owner_nodes[0].attrib != {ANDROID + "name": OWNER_METADATA}:
            raise ValueError("Expected one ordinary repair owner-metadata permission")
        if not debug:
            for node in apps[0].findall("activity"):
                activity = node.get(ANDROID + "name", "")
                if activity.startswith("."):
                    activity = APP_ID + activity
                if activity == CONSENT_PROBE:
                    raise ValueError("Test consent Activity present in release")
            if any(FIXTURE_AUTHORITY in node.get(ANDROID + "authorities", "").split(";")
                   for node in root.findall("queries/provider")):
                raise ValueError("Synthetic fixture query present in release")
    return permissions


def run_aapt2(aapt: Path, archive: Path, kind: str, file: str | None = None) -> str:
    command = [str(aapt), "dump", kind, str(archive)]
    if file is not None:
        command += ["--file", file]
    result = subprocess.run(command, text=True, capture_output=True, timeout=60)
    if result.returncode:
        raise ValueError(f"AAPT2 binary verification failed ({result.returncode}): {result.stderr[:1000]}")
    return result.stdout


def verify_rule_tree(dump: str) -> None:
    """Parse the actual compiled rules, not just the source filename or ID.
    AAPT2's pinned 37.0.0 XML-tree output includes exact structure and raw
    strings; reject additional modes, include rules, attributes or variants.
    """
    stack = []
    root = None
    for line in dump.splitlines():
        if not line.strip():
            continue
        element = re.fullmatch(r"( *)E: ([a-z-]+) \(line=\d+\)", line)
        attr = re.fullmatch(r'( *)A: ([a-z]+)="([^"]*)"(?: \(Raw: "([^"]*)"\))?', line)
        if element:
            depth = len(element.group(1))
            while stack and stack[-1][0] >= depth:
                stack.pop()
            node = ET.Element(element.group(2))
            if stack:
                stack[-1][1].append(node)
            elif root is not None:
                raise ValueError("Multiple binary backup rule roots")
            else:
                root = node
            stack.append((depth, node))
        elif attr and stack and len(attr.group(1)) > stack[-1][0]:
            node = stack[-1][1]
            key, value, raw = attr.group(2, 3, 4)
            if key in node.attrib or (raw is not None and raw != value):
                raise ValueError("Ambiguous binary backup rule attribute")
            node.set(key, value)
        else:
            raise ValueError(f"Unexpected binary backup rule data: {line[:200]}")
    if root is None or root.tag != "data-extraction-rules" or root.attrib:
        raise ValueError("Invalid compiled data-extraction-rules root")
    if len(root) != 2 or {node.tag for node in root} != {"cloud-backup", "device-transfer"}:
        raise ValueError("Both cloud and device-transfer exclusions required")
    for mode in root:
        if mode.attrib or len(mode) != len(BACKUP_DOMAINS) or {node.get("domain") for node in mode} != BACKUP_DOMAINS:
            raise ValueError(f"Incomplete or ambiguous compiled {mode.tag} exclusion domains")
        if any(node.tag != "exclude" or len(node) or
               node.attrib != {"domain": node.get("domain"), "path": "."} for node in mode):
            raise ValueError(f"Unsafe compiled {mode.tag} exclusion")


def verify_packaged_backup_rules(aapt: Path, archive: Path) -> str:
    """A compiled resource reference is numeric: prove its exact ID and
    resolved resource file in the same binary, then check all exclusions.
    Do not accept a merely nonempty reference or trust apkanalyzer's
    human-readable symbolic rendering of a newer Android attribute.
    """
    manifest = run_aapt2(aapt, archive, "xmltree", "AndroidManifest.xml")
    lines = manifest.splitlines()
    app_indices = [i for i, line in enumerate(lines)
                   if re.fullmatch(r" *E: application \(line=\d+\)", line)]
    if len(app_indices) != 1:
        raise ValueError("Expected exactly one compiled application")
    i = app_indices[0]
    depth = len(lines[i]) - len(lines[i].lstrip())
    attrs = []
    for line in lines[i+1:]:
        if len(line) - len(line.lstrip()) <= depth or line.lstrip().startswith("E:"):
            break
        if line.lstrip().startswith("A:"):
            attrs.append(line.strip())
    prefix = "A: http://schemas.android.com/apk/res/android:"
    for name, resource in (("allowBackup", "01010280"), ("fullBackupContent", "010104eb")):
        matching = [x for x in attrs if x.startswith(prefix + name + "(")]
        if matching != [f"{prefix}{name}(0x{resource})=false"]:
            raise ValueError(f"Compiled {name} must be explicitly false")
    reference_attrs = [line for line in attrs if line.startswith(prefix + "dataExtractionRules(")]
    refs = [m.group(1).lower() for line in reference_attrs if (m := re.fullmatch(
        re.escape(prefix) + r"dataExtractionRules\(0x0101063e\)=@(0x[0-9a-fA-F]{8})", line))]
    if len(reference_attrs) != 1 or len(refs) != 1:
        raise ValueError("Missing or ambiguous compiled dataExtractionRules reference")
    table = run_aapt2(aapt, archive, "resources").splitlines()
    resource_lines = [i for i, line in enumerate(table) if re.match(
        r" *resource " + re.escape(refs[0]) + r" ", line, re.IGNORECASE)]
    if len(resource_lines) != 1 or not re.fullmatch(
            r" *resource " + re.escape(refs[0]) + r" xml/data_extraction_rules", table[resource_lines[0]], re.IGNORECASE):
        raise ValueError("Compiled data extraction reference does not resolve to expected resource")
    i = resource_lines[0]
    depth = len(table[i]) - len(table[i].lstrip())
    values = []
    for line in table[i+1:]:
        if not line.strip():
            continue
        if len(line) - len(line.lstrip()) <= depth:
            break
        values.append(line.strip())
    match = re.fullmatch(r"\(\) \(file\) (res/[A-Za-z0-9_./-]+) type=XML", values[0]) if len(values) == 1 else None
    if not match:
        raise ValueError("Expected exactly one default compiled data extraction XML")
    path = match.group(1)
    if ".." in Path(path).parts:
        raise ValueError("Unsafe compiled data extraction XML path")
    verify_rule_tree(run_aapt2(aapt, archive, "xmltree", path))
    print(f"MANIFEST_BINARY_BACKUP_PASS reference={refs[0]} file={path} modes=2 domains={len(BACKUP_DOMAINS)}")
    return refs[0]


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
        if any(permission in line for permission in FORBIDDEN | {ALL_FILES}):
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
        binary_backup_verified = False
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
            if int(args.code) >= 6:
                aapt = Path(sdk) / "build-tools/37.0.0/aapt2"
                if not aapt.is_file() or not os.access(aapt, os.X_OK):
                    raise ValueError(f"Missing executable AAPT2: {aapt}")
                verify_packaged_backup_rules(aapt, args.apk)
                binary_backup_verified = True
            label = args.apk.name
        else:
            path = merged_manifest(args.merged_dir)
            print(f"MANIFEST_PATH {path}")
            xml = path.read_text(encoding="utf-8")
            label = "merged-release"
        inspect(xml, args.code, args.version, args.debug, binary_backup_verified=binary_backup_verified)
    except (ValueError, OSError, subprocess.SubprocessError) as exc:
        print(f"::error::Manifest verification failed: {exc}", file=sys.stderr)
        return 1
    print(f"RELEASE_MANIFEST_PASS artifact={label} version={args.version} code={args.code} debug={str(args.debug).lower()}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
