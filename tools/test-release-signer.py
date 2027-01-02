#!/usr/bin/env python3
"""Regression for apksigner 37 output and the release-shell verification chain.
No actual APK, Android SDK, private key, password or network is used.
"""
import base64
import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent.parent
PARSER = ROOT / "tools/verify-release-signer.py"
SPEC = importlib.util.spec_from_file_location("release_signer", PARSER)
signer = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(signer)
PIN = "a" * 64
OTHER = "b" * 64

# The two prefixes are reproduced from successful prior signing and the failing
# v0.1.2 baseline verification in Build APK #4; digests are synthetic.
HEADER = """Verifies
Verified using v1 scheme (JAR signing): false
Verified using v2 scheme (APK Signature Scheme v2): false
Verified using v3 scheme (APK Signature Scheme v3): true
Verified using v3.1 scheme (APK Signature Scheme v3.1): false
Verified for SourceStamp: false
Number of signers: 1
"""


def report(*records):
    return HEADER + "\n".join(records) + "\n"


def record(prefix, digest=PIN):
    separator = ":" if prefix.startswith("V") else ""
    return f"{prefix}{separator} certificate SHA-256 digest: {digest}"


class SignerParserTest(unittest.TestCase):
    def test_legacy_single_signer(self):
        self.assertEqual(signer.verify_signer(report(record("Signer #1")), PIN), "legacy")

    def test_observed_v3_scheme_signer(self):
        self.assertEqual(signer.verify_signer(report(record("V3.0 Signer")), PIN), "scheme")

    def test_multiple_scheme_reports_same_certificate(self):
        self.assertEqual(signer.verify_signer(
            report(record("V2.0 Signer"), record("V3.0 Signer")), PIN), "scheme")

    def test_pin_normalization(self):
        pin = ":".join(["AA"] * 32)
        self.assertEqual(signer.verify_signer(
            report(record("V3.0 Signer", PIN.upper())), pin), "scheme")

    def test_wrong_certificate_both_formats(self):
        for prefix in ("Signer #1", "V3.0 Signer"):
            with self.subTest(prefix=prefix), self.assertRaises(ValueError):
                signer.verify_signer(report(record(prefix, OTHER)), PIN)

    def test_multiple_schemes_different_certificates_rejected(self):
        with self.assertRaises(ValueError):
            signer.verify_signer(report(record("V2.0 Signer"), record("V3.0 Signer", OTHER)), PIN)

    def test_missing_duplicate_or_multiple_signer_count(self):
        for replacement in ("", "Number of signers: 2", "Number of signers: 1\nNumber of signers: 1"):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                signer.verify_signer(report(record("V3.0 Signer")).replace(
                    "Number of signers: 1", replacement), PIN)

    def test_missing_or_malformed_certificate(self):
        for records in ([], [record("V3.0 Signer", "a" * 63)],
                        [record("V3.0 Signer", "g" * 64)],
                        [record("V3.0 Signer"), "V2.0 Signer certificate SHA-256 digest"]):
            with self.subTest(records=records), self.assertRaises(ValueError):
                signer.verify_signer(report(*records), PIN)

    def test_duplicate_mixed_or_other_signer_records(self):
        for records in ([record("V3.0 Signer"), record("V3.0 Signer")],
                        [record("Signer #1"), record("V3.0 Signer")],
                        [record("Signer #1"), record("Signer #2")],
                        [record("V3.0 Signer"), record("Unrecognized Signer")]):
            with self.subTest(records=records), self.assertRaises(ValueError):
                signer.verify_signer(report(*records), PIN)

    def test_missing_verify_success_or_bad_pin(self):
        for text, pin in ((report(record("Signer #1")).replace("Verifies", "DOES NOT VERIFY"), PIN),
                          (report(record("Signer #1")), ""),
                          (report(record("Signer #1")), "a" * 63)):
            with self.subTest(pin=pin), self.assertRaises(ValueError):
                signer.verify_signer(text, pin)

    def test_cli_does_not_print_certificate_or_pin(self):
        env = dict(os.environ, SPC_RELEASE_CERT_SHA256=PIN)
        p = subprocess.run(["python3", str(PARSER)], env=env, text=True,
                           input=report(record("V3.0 Signer", OTHER)), capture_output=True)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("differs from pinned", p.stderr)
        self.assertNotIn(PIN, p.stdout + p.stderr)
        self.assertNotIn(OTHER, p.stdout + p.stderr)


# Simulate the full shell sequence. Verification is a mock, but the actual shell
# invokes the real parser and real filesystem/checksum operations for candidate.
MOCK_SDK = r'''#!/usr/bin/env python3
import os
from pathlib import Path
import shutil
import sys
tool = Path(sys.argv[0]).name
args = sys.argv[1:]
mode = os.environ["MOCK_MODE"]
name = Path(args[-1]).name
with open(os.environ["MOCK_EVENTS"], "a") as f:
    f.write(f"{tool} {args[0]} {name}\n")
if tool == "zipalign":
    if args[0] != "-c":
        shutil.copyfile(args[-2], args[-1])
elif tool == "apksigner":
    if args[0] == "sign":
        shutil.copyfile(args[-1], args[args.index("--out") + 1])
    elif args[0] == "verify":
        if mode == "verify-exit" and name == "SwipePhotoCleaner-0.1.26.apk":
            sys.exit(1)
        prefix = "Signer #1" if mode == "legacy" else "V3.0 Signer:"
        wrong = ((mode == "bad-baseline" and name == "SwipePhotoCleaner-0.1.26.apk")
                 or (mode == "bad-candidate" and name == "SwipePhotoCleaner-0.1.27.apk")
                 or (mode == "bad-instrumentation" and name == "instrumentation.apk"))
        print("Verifies\nNumber of signers: 1")
        print(prefix + " certificate SHA-256 digest: " + ("b" if wrong else "a") * 64)
    else:
        sys.exit(2)
elif tool == "apkanalyzer":
    base = name == "SwipePhotoCleaner-0.1.26.apk"
    code = "27" if base else ("99" if mode == "bad-version" else "28")
    version = "0.1.26" if base else "0.1.27"
    debug = ' android:debuggable="true"' if mode == "bad-manifest" and not base else ""
    print('<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
          'package="com.marios.swipephotocleaner" android:versionCode="' + code
          + '" android:versionName="' + version + '">')
    print('<uses-permission android:name="android.permission.READ_MEDIA_IMAGES"/>')
    # The immutable code27 baseline and code28 candidate both declare
    # the normal repair metadata permission. Keep their negative cases distinct.
    if (base and mode != "bad-baseline-owner-metadata") or (not base and mode != "missing-owner-metadata"):
        permission = '<uses-permission android:name="com.android.providers.media.permission.ACCESS_MEDIA_OWNER_PACKAGE_NAME"/>'
        print(permission)
        if not base and mode == "duplicate-owner-metadata":
            print(permission)
    # The published code27 baseline and code28 candidate both require the
    # optional all-files declaration. A missing declaration must fail either.
    if (base and mode != "missing-baseline-all-files") or (not base and mode != "missing-candidate-all-files"):
        print('<uses-permission android:name="android.permission.MANAGE_EXTERNAL_STORAGE"/>')
    if mode == "bad-permission" and not base:
        print('<uses-permission android:name="android.permission.INTERNET"/>')
    backup = (' android:allowBackup="false" android:fullBackupContent="false" '
        'android:dataExtractionRules="@ref/0x7f0c0000"')
    if (mode == "bad-backup" and not base) or (mode == "bad-baseline-backup" and base):
        backup = backup.replace('android:allowBackup="false"', 'android:allowBackup="true"')
    print('<application' + debug + backup + '/></manifest>')
elif tool == "aapt2":
    base = any(Path(arg).name == "SwipePhotoCleaner-0.1.26.apk" for arg in args)
    if args[:2] == ["dump", "xmltree"] and args[-1] == "AndroidManifest.xml":
        print("E: manifest (line=1)\n    E: application (line=40)")
        prefix = "      A: http://schemas.android.com/apk/res/android:"
        print(prefix + "allowBackup(0x01010280)=" + ("true" if (mode == "bad-backup" and not base) or (mode == "bad-baseline-backup" and base) else "false"))
        print(prefix + "fullBackupContent(0x010104eb)=false")
        print(prefix + "dataExtractionRules(0x0101063e)=@0x7f0c0000")
    elif args[:2] == ["dump", "resources"]:
        resource = "other" if mode == "bad-backup-resource" and not base else "data_extraction_rules"
        print("  type xml id=0c entryCount=1")
        print("    resource 0x7f0c0000 xml/" + resource)
        print("      () (file) res/xml/data_extraction_rules.xml type=XML")
    elif args[:2] == ["dump", "xmltree"] and args[-1] == "res/xml/data_extraction_rules.xml":
        print("E: data-extraction-rules (line=4)")
        modes = ["cloud-backup"] if mode == "bad-backup-rules" and not base else ["cloud-backup", "device-transfer"]
        for backup_mode in modes:
            print("    E: " + backup_mode + " (line=5)")
            for domain in ("root","file","database","sharedpref","external","device_root",
                           "device_file","device_database","device_sharedpref"):
                print("        E: exclude (line=6)")
                print(f'          A: domain="{domain}" (Raw: "{domain}")')
                print('          A: path="." (Raw: ".")')
    else:
        sys.exit(2)
else:
    sys.exit(2)
'''
MOCK_SHA = r'''#!/bin/sh
# The actual v0.1.26 hash is pinned in production; only the mock baseline check
# is substituted because this fixture is not an APK. Candidate hash is real.
if [ "$1" = "-c" ]; then
    cat >/dev/null
    [ "$MOCK_MODE" != bad-baseline-hash ]
else
    exec /usr/bin/sha256sum "$@"
fi
'''


class SigningChainTest(unittest.TestCase):
    def run_mode(self, mode):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            sdk = root / "sdk/build-tools/37.0.0"
            sdk.mkdir(parents=True)
            for name in ("zipalign", "apksigner", "aapt2"):
                path = sdk / name
                path.write_text(MOCK_SDK)
                path.chmod(0o755)
            analyzer = root / "sdk/cmdline-tools/22.0/bin/apkanalyzer"
            analyzer.parent.mkdir(parents=True)
            analyzer.write_text(MOCK_SDK)
            analyzer.chmod(0o755)
            bin_dir = root / "bin"
            bin_dir.mkdir()
            sha = bin_dir / "sha256sum"
            sha.write_text(MOCK_SHA)
            sha.chmod(0o755)
            (root / "tools").mkdir()
            for name in ("sign-release-apks.sh", "verify-release-signer.py", "verify-release-manifest.py"):
                shutil.copyfile(ROOT / "tools" / name, root / "tools" / name)
            for name in ("app/build/outputs/apk/release/app-release-unsigned.apk",
                         "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk",
                         "runner/spc-release/SwipePhotoCleaner-0.1.26.apk"):
                path = root / name
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("synthetic mock fixture: " + name)
            env = dict(os.environ, MOCK_MODE=mode, MOCK_EVENTS=str(root / "events"),
                       ANDROID_HOME=str(root / "sdk"), RUNNER_TEMP=str(root / "runner"),
                       SPC_RELEASE_KEYSTORE_B64=base64.b64encode(b"not-a-key").decode(),
                       SPC_RELEASE_KEYSTORE_PASSWORD="not-a-password", SPC_RELEASE_CERT_SHA256=PIN,
                       PATH=str(bin_dir) + os.pathsep + os.environ["PATH"])
            proc = subprocess.run(["bash", "tools/sign-release-apks.sh"], cwd=root,
                                  env=env, capture_output=True, text=True, timeout=15)
            events = (root / "events").read_text().splitlines() if (root / "events").exists() else []
            output = proc.stdout + proc.stderr
            sums = (root / "runner/spc-release/SHA256SUMS.txt").exists()
            return proc.returncode, output, events, sums

    def test_full_signing_chain_both_formats(self):
        for mode in ("legacy", "scheme"):
            with self.subTest(mode=mode):
                code, output, events, sums = self.run_mode(mode)
                self.assertEqual(code, 0, output)
                self.assertEqual(output.count("RELEASE_SIGNER_PIN_PASS"), 3)
                self.assertEqual(output.count("RELEASE_MANIFEST_PASS"), 2)
                self.assertEqual(output.count("MANIFEST_BINARY_BACKUP_PASS"), 2)
                self.assertIn("RELEASE_SIGNATURE_AND_MANIFEST_PASS version=0.1.27 code=28", output)
                self.assertTrue(sums)
                verifies = [x for x in events if x.startswith("apksigner verify")]
                self.assertEqual(verifies, [
                    "apksigner verify SwipePhotoCleaner-0.1.26.apk",
                    "apksigner verify SwipePhotoCleaner-0.1.27.apk",
                    "apksigner verify instrumentation.apk",
                ])

    def test_fail_closed_at_each_chain_boundary(self):
        for mode, attempted_verifications in (
            ("bad-baseline-hash", 0), ("verify-exit", 1), ("bad-baseline", 1),
            ("bad-baseline-backup", 1), ("bad-baseline-owner-metadata", 1), ("missing-baseline-all-files", 1), ("bad-candidate", 2), ("missing-candidate-all-files", 2), ("bad-instrumentation", 3), ("bad-manifest", 2),
            ("bad-version", 2), ("bad-permission", 2), ("missing-owner-metadata", 2),
            ("duplicate-owner-metadata", 2), ("bad-backup", 2),
            ("bad-backup-resource", 2), ("bad-backup-rules", 2)
        ):
            with self.subTest(mode=mode):
                code, output, events, sums = self.run_mode(mode)
                self.assertNotEqual(code, 0, output)
                self.assertFalse(sums)
                self.assertNotIn("RELEASE_SIGNATURE_AND_MANIFEST_PASS", output)
                self.assertEqual(sum(x.startswith("apksigner verify") for x in events),
                                 attempted_verifications)


if __name__ == "__main__":
    unittest.main(verbosity=2)
