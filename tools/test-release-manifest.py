#!/usr/bin/env python3
"""Host regressions for actual merged/packaged manifest guard; no SDK needed."""
import contextlib
import importlib.util
import io
from pathlib import Path
import re
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent
SPEC = importlib.util.spec_from_file_location("manifest_guard", ROOT / "tools/verify-release-manifest.py")
guard = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(guard)
XML = '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
 xmlns:tools="http://schemas.android.com/tools" package="com.marios.swipephotocleaner"
 android:versionName="0.1.4" android:versionCode="5">
 <uses-permission android:name="android.permission.READ_MEDIA_IMAGES"/>
 <uses-permission android:name="android.permission.READ_MEDIA_VIDEO"/>
 <application android:allowBackup="false"/>
</manifest>'''


class ManifestTest(unittest.TestCase):
    def check(self, xml=XML, code="5", version="0.1.4", debug=False):
        with contextlib.redirect_stdout(io.StringIO()):
            return guard.inspect(xml, code, version, debug)

    def test_release_identity_independent_of_field_order(self):
        self.assertIn("android.permission.READ_MEDIA_IMAGES", self.check())

    def test_historical_baseline(self):
        self.check(XML.replace('versionName="0.1.4"', 'versionName="0.1.3"')
                   .replace('versionCode="5"', 'versionCode="4"'), code="4", version="0.1.3")

    def test_debug_only_when_expected(self):
        debug = XML.replace("<application ", '<application android:debuggable="true" ')
        self.check(debug, debug=True)
        with self.assertRaisesRegex(ValueError, "debuggable"):
            self.check(debug)
        with self.assertRaisesRegex(ValueError, "debuggable"):
            self.check(debug= True)
        self.check(XML.replace("<application ", '<application android:debuggable="false" '))

    def test_wrong_package_version_code_or_name(self):
        for old, new in (("com.marios.swipephotocleaner", "com.example.other"),
                         ('versionCode="5"', 'versionCode="6"'),
                         ('versionName="0.1.4"', 'versionName="0.1.3"')):
            with self.subTest(old=old), self.assertRaisesRegex(ValueError, "identity/version"):
                self.check(XML.replace(old, new))

    def test_forbidden_permissions_both_element_forms(self):
        for permission in guard.FORBIDDEN:
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                with self.subTest(permission=permission, tag=tag), self.assertRaisesRegex(ValueError, permission):
                    self.check(XML.replace("<application ", f'<{tag} android:name="{permission}"/>\n<application '))

    def test_candidate_backup_flags_and_all_domain_exclusions(self):
        manifest = XML.replace('versionCode="5"', 'versionCode="6"').replace(
            'versionName="0.1.4"', 'versionName="0.1.5"').replace(
            'android:allowBackup="false"', 'android:allowBackup="false" '
            'android:fullBackupContent="false" android:dataExtractionRules="@xml/data_extraction_rules"')
        self.check(manifest, code="6", version="0.1.5")
        for flag in ('android:allowBackup="false"', 'android:fullBackupContent="false"',
                     'android:dataExtractionRules="@xml/data_extraction_rules"'):
            with self.subTest(flag=flag), self.assertRaises(ValueError):
                self.check(manifest.replace(flag, ''), code="6", version="0.1.5")
        root = ET.parse(ROOT / "app/src/main/res/xml/data_extraction_rules.xml").getroot()
        self.assertEqual("data-extraction-rules", root.tag)
        expected = {"root", "file", "database", "sharedpref", "external", "device_root",
                    "device_file", "device_database", "device_sharedpref"}
        for mode in ("cloud-backup", "device-transfer"):
            self.assertEqual(1, len(root.findall(mode)))
            rules = root.find(mode)
            self.assertEqual(expected, {node.get("domain") for node in rules})
            self.assertTrue(all(n.tag == "exclude" and n.get("path") == "." for n in rules))
            self.assertEqual(len(expected), len(rules))

    def test_required_image_scope(self):
        with self.assertRaisesRegex(ValueError, "gallery image permission"):
            self.check(XML.replace("READ_MEDIA_IMAGES", "READ_MEDIA_VISUAL_USER_SELECTED"))

    def test_fail_closed_malformed_or_missing_application(self):
        for xml in ("not XML", XML.replace("<application android:allowBackup=\"false\"/>", ""),
                    XML.replace("</manifest>", "<application/></manifest>"),
                    XML.replace('android:name="android.permission.READ_MEDIA_IMAGES"', "")):
            with self.subTest(xml=xml), self.assertRaises(ValueError):
                self.check(xml)

    def test_do_not_treat_source_marker_as_removed_in_final_xml(self):
        with self.assertRaisesRegex(ValueError, "Unresolved manifest-merger marker"):
            self.check(XML.replace("<application ", '<uses-permission android:name="android.permission.INTERNET" tools:node="remove"/>\n<application '))

    def test_missing_and_duplicate_merged_xml_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            with self.assertRaises(ValueError):
                guard.merged_manifest(p)
            a = p / "processReleaseManifestForPackage/AndroidManifest.xml"
            a.parent.mkdir()
            a.write_text(XML)
            self.assertEqual(guard.merged_manifest(p), a)
            unrelated = p / "merged_manifests/debug/AndroidManifest.xml"
            unrelated.parent.mkdir(parents=True)
            unrelated.write_text(XML)
            self.assertEqual(guard.merged_manifest(p), a)
            duplicate = p / "packaged_manifests/release/AndroidManifest.xml"
            duplicate.parent.mkdir(parents=True)
            duplicate.write_text(XML)
            with self.assertRaises(ValueError):
                guard.merged_manifest(p)

    def test_merger_provenance_prints_actual_entry(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "manifest-merger-release-report.txt"
            p.write_text("root\nuses-permission#android.permission.INTERNET\nREMOVED from lib example\n")
            with contextlib.redirect_stdout(io.StringIO()) as log:
                guard.print_merger_provenance(p)
            self.assertIn("REMOVED from lib example", log.getvalue())

    def test_candidate_workflow_manifest_versions_match_app(self):
        # Keep explicitly pinned expected identity (independent of the actual
        # merged XML/APK), but reject stale pins when updating the candidate.
        gradle = (ROOT / "app/build.gradle.kts").read_text()
        codes = re.findall(r'^\s*versionCode\s*=\s*(\d+)\s*$', gradle, re.M)
        names = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', gradle, re.M)
        self.assertEqual(len(codes), 1)
        self.assertEqual(len(names), 1)
        expected = (codes[0], names[0])
        for workflow in ("screenshots.yml", "build-apk.yml"):
            with self.subTest(workflow=workflow):
                lines = (ROOT / ".github/workflows" / workflow).read_text().splitlines()
                checks = [line for line in lines if
                          "python3 tools/verify-release-manifest.py " in line]
                self.assertEqual(len(checks), 2)
                for check in checks:
                    pin = re.search(r"--code (\d+) --version ([^\s]+)", check)
                    self.assertIsNotNone(pin, check)
                    self.assertEqual(pin.groups(), expected, check)

    def test_source_has_explicit_forbidden_removals(self):
        source = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
        for permission in guard.FORBIDDEN:
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                matches = [node for node in source.findall(tag)
                           if node.get(guard.ANDROID + "name") == permission]
                self.assertEqual(len(matches), 1)
                self.assertEqual(matches[0].get(guard.TOOLS + "node"), "remove")


if __name__ == "__main__":
    unittest.main(verbosity=2)
