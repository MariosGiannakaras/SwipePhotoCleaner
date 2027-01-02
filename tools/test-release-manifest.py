#!/usr/bin/env python3
"""Host regressions for actual merged/packaged manifest guard; no SDK needed."""
import contextlib
import importlib.util
import io
from pathlib import Path
import re
import tempfile
import unittest
from unittest.mock import patch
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
        for permission in guard.FORBIDDEN | {guard.ALL_FILES}:
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                with self.subTest(permission=permission, tag=tag), self.assertRaisesRegex(ValueError, permission):
                    self.check(XML.replace("<application ", f'<{tag} android:name="{permission}"/>\n<application '))

    def test_candidate_repair_permission_and_fixture_isolation(self):
        manifest = XML.replace('versionCode="5"', 'versionCode="22"').replace(
            'versionName="0.1.4"', 'versionName="0.1.21"').replace(
            'android:allowBackup="false"', 'android:allowBackup="false" '
            'android:fullBackupContent="false" android:dataExtractionRules="@xml/data_extraction_rules"')
        owner = f'<uses-permission android:name="{guard.OWNER_METADATA}"/>'
        candidate = manifest.replace("<application ", owner + "\n <application ")
        self.assertIn(guard.OWNER_METADATA, self.check(candidate, "22", "0.1.21"))
        current = candidate.replace('versionCode="22"', 'versionCode="23"').replace(
            'versionName="0.1.21"', 'versionName="0.1.22"')
        self.assertIn(guard.OWNER_METADATA, self.check(current, "23", "0.1.22"))
        with self.assertRaisesRegex(ValueError, "repair owner-metadata"):
            self.check(current.replace(owner, ""), "23", "0.1.22")
        next_candidate = current.replace('versionCode="23"', 'versionCode="24"').replace(
            'versionName="0.1.22"', 'versionName="0.1.23"')
        self.assertIn(guard.OWNER_METADATA, self.check(next_candidate, "24", "0.1.23"))
        with self.assertRaisesRegex(ValueError, "repair owner-metadata"):
            self.check(next_candidate.replace(owner, ""), "24", "0.1.23")
        current_candidate = next_candidate.replace('versionCode="24"', 'versionCode="25"').replace(
            'versionName="0.1.23"', 'versionName="0.1.24"')
        self.assertIn(guard.OWNER_METADATA, self.check(current_candidate, "25", "0.1.24"))
        with self.assertRaisesRegex(ValueError, "repair owner-metadata"):
            self.check(current_candidate.replace(owner, ""), "25", "0.1.24")
        for bad in (manifest, candidate.replace(owner, owner + owner),
                    candidate.replace(owner, owner.replace("/>", ' android:maxSdkVersion="35"/>')),
                    candidate.replace(owner, owner.replace("uses-permission", "uses-permission-sdk-23"))):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "repair owner-metadata"):
                self.check(bad, "22", "0.1.21")
        probe = candidate.replace("/>\n</manifest>",
            f'><activity android:name="{guard.CONSENT_PROBE}" android:exported="false"/></application>\n</manifest>')
        query = candidate.replace("<application ", f'<queries><provider android:authorities="{guard.FIXTURE_AUTHORITY}"/></queries><application ')
        for bad in (probe, query):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "present in release"):
                self.check(bad, "22", "0.1.21")
            self.check(bad.replace("<application ", '<application android:debuggable="true" '),
                       "22", "0.1.21", debug=True)

    def test_all_files_special_permission_versioned_contract(self):
        manifest = XML.replace('versionCode="5"', 'versionCode="26"').replace(
            'versionName="0.1.4"', 'versionName="0.1.25"').replace(
            'android:allowBackup="false"', 'android:allowBackup="false" '
            'android:fullBackupContent="false" android:dataExtractionRules="@xml/data_extraction_rules"')
        owner = f'<uses-permission android:name="{guard.OWNER_METADATA}"/>'
        baseline = manifest.replace("<application ", owner + "\n <application ")
        self.check(baseline, "26", "0.1.25")
        access = f'<uses-permission android:name="{guard.ALL_FILES}"/>'
        with self.assertRaisesRegex(ValueError, guard.ALL_FILES):
            self.check(baseline.replace("<application ", access + "\n <application "), "26", "0.1.25")
        candidate = baseline.replace('versionCode="26"', 'versionCode="27"').replace(
            'versionName="0.1.25"', 'versionName="0.1.26"')
        allowed = candidate.replace("<application ", access + "\n <application ")
        self.assertIn(guard.ALL_FILES, self.check(allowed, "27", "0.1.26"))
        for bad in (candidate, allowed.replace(access, access + access),
                    allowed.replace(access, access.replace("uses-permission", "uses-permission-sdk-23")),
                    allowed.replace(access, access.replace("/>", ' android:maxSdkVersion="35"/>'))):
            with self.subTest(bad=bad), self.assertRaisesRegex(ValueError, "all-files"):
                self.check(bad, "27", "0.1.26")
        with self.assertRaisesRegex(ValueError, "android.permission.INTERNET"):
            self.check(allowed.replace("<application ", '<uses-permission android:name="android.permission.INTERNET"/>\n<application '), "27", "0.1.26")

    def test_current_candidate_retains_all_files_contract(self):
        manifest = XML.replace('versionCode="5"', 'versionCode="28"').replace(
            'versionName="0.1.4"', 'versionName="0.1.27"').replace(
            'android:allowBackup="false"', 'android:allowBackup="false" '
            'android:fullBackupContent="false" android:dataExtractionRules="@xml/data_extraction_rules"')
        owner = f'<uses-permission android:name="{guard.OWNER_METADATA}"/>'
        access = f'<uses-permission android:name="{guard.ALL_FILES}"/>'
        candidate = manifest.replace("<application ", owner + "\n " + access + "\n <application ")
        self.assertIn(guard.ALL_FILES, self.check(candidate, "28", "0.1.27"))
        with self.assertRaisesRegex(ValueError, "all-files"):
            self.check(candidate.replace(access, ""), "28", "0.1.27")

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

    def binary_fixture(self):
        manifest = """E: manifest (line=1)
    E: application (line=40)
      A: http://schemas.android.com/apk/res/android:allowBackup(0x01010280)=false
      A: http://schemas.android.com/apk/res/android:fullBackupContent(0x010104eb)=false
      A: http://schemas.android.com/apk/res/android:dataExtractionRules(0x0101063e)=@0x7f0c0000
        E: activity (line=41)
"""
        table = """  type xml id=0c entryCount=1
    resource 0x7f0c0000 xml/data_extraction_rules
      () (file) res/xml/data_extraction_rules.xml type=XML
"""
        lines = ["E: data-extraction-rules (line=4)"]
        for mode in ("cloud-backup", "device-transfer"):
            lines.append(f"    E: {mode} (line=5)")
            for domain in sorted(guard.BACKUP_DOMAINS):
                lines += ['        E: exclude (line=6)', f'          A: domain="{domain}" (Raw: "{domain}")',
                          '          A: path="." (Raw: ".")']
        return manifest, table, "\n".join(lines)

    def verify_binary(self, manifest, table, rules):
        with patch.object(guard, "run_aapt2", side_effect=[manifest, table, rules]) as run:
            ref=guard.verify_packaged_backup_rules(Path("aapt2"), Path("actual-binary"))
            self.assertEqual([call.args[2:] for call in run.call_args_list],
                             [("xmltree", "AndroidManifest.xml"), ("resources",),
                              ("xmltree", "res/xml/data_extraction_rules.xml")])
            return ref

    def test_actual_binary_numeric_reference_and_all_rules(self):
        self.assertEqual("0x7f0c0000", self.verify_binary(*self.binary_fixture()))
        xml=XML.replace('versionCode="5"', 'versionCode="6"').replace(
            'versionName="0.1.4"', 'versionName="0.1.5"').replace(
            'android:allowBackup="false"', 'android:allowBackup="false" '
            'android:fullBackupContent="false" android:dataExtractionRules="@ref/0x7f0c0000"')
        with self.assertRaisesRegex(ValueError, "data extraction"):
            self.check(xml, code="6", version="0.1.5")
        guard.inspect(xml, "6", "0.1.5", False, binary_backup_verified=True)

    def test_binary_manifest_reference_missing_wrong_or_wrong_node_fails(self):
        manifest, table, rules = self.binary_fixture()
        for replacement in (manifest.replace("0x7f0c0000", "0x7f0c0001"),
                            manifest.replace("=false", "=true", 1),
                            manifest.replace("dataExtractionRules", "unknownAttribute"),
                            manifest.replace("      A: http://schemas.android.com/apk/res/android:dataExtractionRules",
                                             "        E: activity (line=41)\n          A: http://schemas.android.com/apk/res/android:dataExtractionRules")):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                self.verify_binary(replacement, table, rules)

    def test_binary_resource_wrong_name_or_alternate_config_fails(self):
        manifest, table, rules = self.binary_fixture()
        for replacement in (table.replace("xml/data_extraction_rules", "xml/alternate", 1),
                            table+"      (night) (file) res/xml/alternate.xml type=XML\n",
                            table.replace("type=XML", "type=RAW")):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                self.verify_binary(manifest, replacement, rules)

    def test_binary_rules_missing_domain_include_or_wrong_path_fails(self):
        manifest, table, rules = self.binary_fixture()
        for replacement in (rules.replace('A: domain="root" (Raw: "root")', 'A: domain="file" (Raw: "file")', 1),
                            rules.replace("E: exclude", "E: include", 1),
                            rules.replace('path="." (Raw: ".")', 'path="other" (Raw: "other")', 1),
                            rules.replace("device-transfer", "unknown-mode"),
                            rules+"\nE: extra (line=99)"):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                self.verify_binary(manifest, table, replacement)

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
        for workflow, count in (("screenshots.yml", 2), ("build-apk.yml", 2), ("audit-compatibility.yml", 1)):
            with self.subTest(workflow=workflow):
                lines = (ROOT / ".github/workflows" / workflow).read_text().splitlines()
                checks = [line for line in lines if
                          "python3 tools/verify-release-manifest.py " in line]
                self.assertEqual(len(checks), count)
                for check in checks:
                    pin = re.search(r"--code (\d+) --version ([^\s]+)", check)
                    self.assertIsNotNone(pin, check)
                    self.assertEqual(pin.groups(), expected, check)

    def test_candidate_and_prior_release_chain_pins_agree(self):
        gradle = (ROOT / "app/build.gradle.kts").read_text()
        code = int(re.search(r'^\s*versionCode\s*=\s*(\d+)\s*$', gradle, re.M)[1])
        version = re.search(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', gradle, re.M)[1]
        signer = (ROOT / "tools/sign-release-apks.sh").read_text()
        workflow = (ROOT / ".github/workflows/build-apk.yml").read_text()
        upgrade = (ROOT / "tools/verify-release-upgrade.sh").read_text()
        stages = ROOT / "app/src/androidTest/java/com/marios/swipephotocleaner/data"
        stage = (stages / "ReleaseUpgradeLegacyStageTest.java").read_text()
        verify = (stages / "ReleaseUpgradeDeviceTest.kt").read_text()
        release_pins = re.findall(r'assert_release "\$out/SwipePhotoCleaner-([^"]+)\.apk" (\d+) ([^\s]+)', signer)
        self.assertEqual(len(release_pins), 2)
        baseline, candidate = release_pins
        prior, prior_code, prior_label = baseline
        self.assertEqual(prior, prior_label)
        self.assertEqual(int(prior_code) + 1, code)
        self.assertNotEqual(prior, version)
        self.assertEqual(candidate, (version, str(code), version))
        self.assertIn(f"gh release download v{prior}", workflow)
        self.assertIn(f"gh release create v{version} SwipePhotoCleaner-{version}.apk", workflow)
        self.assertIn(f'adb install "$dir/SwipePhotoCleaner-{prior}.apk"', upgrade)
        self.assertIn(f'adb install -r "$dir/SwipePhotoCleaner-{version}.apk"', upgrade)
        self.assertEqual(re.findall(r"^launch (\d+)$", upgrade, re.M),
                         [prior_code, str(code), str(code)])
        self.assertIn(f"signed version {prior_code} -> {code}", upgrade)
        pin = rf"([a-f0-9]{{64}})  SwipePhotoCleaner-{re.escape(prior)}\.apk"
        hashes = [re.findall(pin, source) for source in (workflow, signer)]
        self.assertEqual(len(hashes[0]), 1)
        self.assertEqual(hashes[0], hashes[1])
        stage_marker = re.search(r'RELEASE_UPGRADE_STAGE_PASS version=\d+ schema=\d+ fixture=committed', stage)[0]
        self.assertIn(f"version={prior_code} ", stage_marker)
        self.assertIn(stage_marker, upgrade)
        self.assertIn(f"assertEquals({prior_code}L, context", stage)
        verify_marker = f"RELEASE_UPGRADE_VERIFY_PASS version={code} fixture=preserved"
        self.assertIn(verify_marker, verify)
        self.assertIn(verify_marker, upgrade)
        self.assertIn(f"assertEquals({code}L, context", verify)
        # Keep the actual migration endpoint pinned to the current Room schema.
        database = (ROOT / "app/src/main/java/com/marios/swipephotocleaner/data/AppDatabase.kt").read_text()
        schemas = re.findall(r"^\s*version\s*=\s*(\d+)\s*,\s*$", database, re.M)
        self.assertEqual(len(schemas), 1)
        self.assertIn(f"assertEquals({schemas[0]}, database.openHelper.writableDatabase.version)", verify)
        # The owned recovery probe creates the current schema, not the
        # immutable upgrade baseline. Check both actual reopen assertions.
        journal = (ROOT / "app/src/androidTest/java/com/marios/swipephotocleaner/data/RepairCapabilityProbe.kt").read_text()
        for owner in ("first", "reopened"):
            self.assertIn(f"assertEquals({schemas[0]}, {owner}.openHelper.writableDatabase.version)", journal)
        baseline_schema = re.search(r"schema=(\d+) ", stage_marker)[1]
        self.assertIn(f"assertEquals({baseline_schema}, legacy.getVersion())", stage)
        # The independent viewport lane must compare the same actual release,
        # not a stale baseline with an easier viewport regression threshold.
        screenshots = (ROOT / ".github/workflows/screenshots.yml").read_text()
        driver = (ROOT / "tools/capture-photo-viewport.py").read_text()
        comparator = (ROOT / "tools/verify-photo-viewport.py").read_text()
        lane = (ROOT / "tools/run-m07-emulator-lane.sh").read_text()
        self.assertIn(f"gh release download v{prior}", screenshots)
        self.assertEqual(re.findall(pin, screenshots), hashes[0])
        self.assertIn(f"BASE_SHA = '{hashes[0][0]}'", driver)
        self.assertIn(f"spc-viewport-baseline/SwipePhotoCleaner-{prior}.apk", lane)
        self.assertIn(f"record_version(args.baseline, {prior_code},", driver)
        self.assertIn(f"record_version(args.candidate, {code},", driver)
        self.assertIn(f"if version == {code}:", driver)
        self.assertIn(f"for version in ('{prior_code}', '{code}'):", driver)
        self.assertIn(f'baseline.get("version") == {prior_code} and candidate.get("version") == {code}', comparator)

    def test_native_splash_targets_reuse_launcher_geometry_and_settle(self):
        res = ROOT / "app/src/main/res"
        source = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
        base = ET.parse(res / "values/themes.xml").getroot()
        a = guard.ANDROID
        theme = source.find("application").get(a + "theme")
        self.assertEqual(theme, "@style/Theme.SwipePhotoCleaner")
        self.assertEqual(base.find("style[@name='Theme.SwipePhotoCleaner.Base']").get("parent"),
                         "android:style/Theme.Material.Light.NoActionBar")
        for version in ("values-v31", "values-v33"):
            native = ET.parse(res / version / "themes.xml").getroot()
            self.assertEqual(native.find(".//item[@name='android:windowSplashScreenAnimatedIcon']").text,
                             "@drawable/ic_splash_animated")
            self.assertEqual(native.find(".//item[@name='android:windowSplashScreenAnimationDuration']").text,
                             "1700")
            self.assertEqual(native.find(".//item[@name='android:windowSplashScreenBackground']").text,
                             "#192538")
        launcher = ET.parse(res / "drawable/ic_launcher_foreground.xml").getroot()
        vector = ET.parse(res / "drawable/ic_splash_motion.xml").getroot()
        self.assertEqual(vector.attrib, launcher.attrib)
        named = {n.get(a + "name"): n for n in vector.iter() if n.get(a + "name")}
        groups = {g.get(a + "name"): g for g in launcher.iter("group") if g.get(a + "name")}
        animated = ET.parse(res / "drawable/ic_splash_animated.xml").getroot()
        self.assertEqual(animated.get(a + "drawable"), "@drawable/ic_splash_motion")
        targets = {t.get(a + "name"): t for t in animated.findall("target")}
        expected = {
            "leftCard": {"rotation": (0, -13, 650, 480), "translateX": (24, 0, 650, 480)},
            "rightCard": {"rotation": (0, 13, 710, 480), "translateX": (-24, 0, 710, 480)},
            "leftShaft": {"trimPathEnd": (0, 1, 960, 330), "strokeAlpha": (.84, 1, 1530, 170)},
            "rightShaft": {"trimPathEnd": (0, 1, 1020, 330), "strokeAlpha": (.84, 1, 1530, 170)},
            "leftHead": {"trimPathEnd": (0, 1, 1220, 250), "strokeAlpha": (.84, 1, 1530, 170)},
            "rightHead": {"trimPathEnd": (0, 1, 1280, 250), "strokeAlpha": (.84, 1, 1530, 170)},
        }
        self.assertEqual(set(targets), set(expected))
        self.assertEqual(len(animated.findall("target")), len(expected))
        for name, target in targets.items():
            anim = target.get(a + "animation").split("/")[-1]
            root = ET.parse(res / "animator" / (anim + ".xml")).getroot()
            self.assertEqual(root.get(a + "ordering"), "together")
            actual = {}
            for animator in root.iter("objectAnimator"):
                prop = animator.get(a + "propertyName")
                self.assertNotIn(prop, actual)
                actual[prop] = (float(animator.get(a + "valueFrom")), float(animator.get(a + "valueTo")),
                                int(animator.get(a + "startOffset")), int(animator.get(a + "duration")))
                self.assertEqual(actual[prop][0], float(named[name].get(a + prop)))
                self.assertEqual(animator.get(a + "interpolator"), "@android:interpolator/fast_out_slow_in")
                if name in groups:
                    self.assertEqual(actual[prop][1], float(groups[name].get(a + prop, "0")))
                else:
                    self.assertEqual(actual[prop][1], 1)
                self.assertLessEqual(actual[prop][2] + actual[prop][3], 1700)
            self.assertEqual(actual, expected[name])
        # The centered card never moves. Final painted geometry and colors
        # exactly match the launcher, including the split arrow subpaths.
        original_paths = list(launcher.iter("path"))
        motion_paths = list(vector.iter("path"))
        self.assertEqual([n.attrib for n in motion_paths[:5]], [n.attrib for n in original_paths[:5]])
        for index, direction in enumerate(("left", "right")):
            prior = original_paths[5 + index].attrib
            shaft, head = (named[direction + part] for part in ("Shaft", "Head"))
            self.assertEqual(shaft.get(a + "pathData") + " " + head.get(a + "pathData"), prior[a + "pathData"])
            ignored = {a + prop for prop in ("pathData", "name", "trimPathEnd", "strokeAlpha")}
            for node in (shaft, head):
                self.assertEqual({k:v for k,v in node.attrib.items() if k not in ignored},
                                 {k:v for k,v in prior.items() if k not in ignored})

    def test_source_has_explicit_forbidden_removals(self):
        source = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
        for permission in guard.FORBIDDEN:
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                matches = [node for node in source.findall(tag)
                           if node.get(guard.ANDROID + "name") == permission]
                self.assertEqual(len(matches), 1)
                self.assertEqual(matches[0].get(guard.TOOLS + "node"), "remove")
        all_files = [node for node in source.findall("uses-permission")
                     if node.get(guard.ANDROID + "name") == guard.ALL_FILES]
        self.assertEqual(len(all_files), 1)
        self.assertEqual(all_files[0].attrib, {guard.ANDROID + "name": guard.ALL_FILES})
        sdk23 = [node for node in source.findall("uses-permission-sdk-23")
                 if node.get(guard.ANDROID + "name") == guard.ALL_FILES]
        self.assertEqual(len(sdk23), 1)
        self.assertEqual(sdk23[0].get(guard.TOOLS + "node"), "remove")


if __name__ == "__main__":
    unittest.main(verbosity=2)
