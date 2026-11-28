import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import prepare_tester as candidate


class TesterBundleTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.commit = "1" * 40
        self.tree = "2" * 40
        self.cert = "a" * 64
        name, code = candidate.version()
        self.name = candidate.apk_name(self.commit)
        package = candidate.PACKAGE
        self.badging = "\n".join([
            f"package: name='{package}' versionCode='{code}' versionName='{name}' platformBuildVersionName='16' compileSdkVersion='36'",
            f"sdkVersion:'{candidate.MIN_SDK}'", f"targetSdkVersion:'{candidate.TARGET_SDK}'",
            f"launchable-activity: name='{candidate.ACTIVITY}' label='' icon=''",
            "application-label:'PRPlus (wersja testowa)'",
            *(f"uses-permission: name='{permission}'" for permission in sorted(candidate.ALLOWED_PERMISSIONS)),
        ])
        self.backup = "\n".join(["E: data-extraction-rules (line=1)", *(
            f'  E: {section} (line=2)\n    E: exclude (line=3)\n      A: domain="database"\n      A: path="."'
            for section in ("cloud-backup", "device-transfer"))])
        self.manifest = "\n".join([*(f"    A: android:{flag}(0x100)=(type 0x12)0x0"
                                     for flag in ("allowBackup", "fullBackupContent", "usesCleartextTraffic")),
                                  "    A: android:dataExtractionRules(0x100)=@0x123",
                                  f'    A: android:authorities(0x100)="{package}.androidx-startup"'])

    def test_manifest_requires_versioned_own_package_and_no_debug_features(self):
        candidate.manifest_contract(self.badging, self.manifest)
        for extra in ("debuggable", "testOnly", "networkSecurityConfig"):
            with self.subTest(extra=extra), self.assertRaisesRegex(ValueError, "Debug/test-only"):
                candidate.manifest_contract(self.badging, self.manifest + f"\nandroid:{extra}(0x100)=0x1")
        with self.assertRaisesRegex(ValueError, "API levels"):
            candidate.manifest_contract(self.badging.replace("sdkVersion:'26'", "sdkVersion:'25'"), self.manifest)
        for kind in ("uses-permission", "uses-permission-sdk-23"):
            with self.subTest(kind=kind), self.assertRaisesRegex(ValueError, "Unexpected candidate permissions"):
                candidate.manifest_contract(self.badging + f"\n{kind}: name='android.permission.READ_CONTACTS'", self.manifest)

    def test_backup_and_authority_are_bound(self):
        with self.assertRaisesRegex(ValueError, "allowBackup"):
            candidate.manifest_contract(self.badging, self.manifest.replace("allowBackup(0x100)=(type 0x12)0x0",
                                                                           "allowBackup(0x100)=(type 0x12)0xffffffff"))
        with self.assertRaisesRegex(ValueError, "provider authority"):
            candidate.manifest_contract(self.badging, self.manifest.replace(".candidate.androidx-startup", ".androidx-startup"))

    def test_packaged_backup_contract_requires_both_paths(self):
        candidate.backup_contract(self.backup)
        with self.assertRaisesRegex(ValueError, "both backup and device transfer"):
            candidate.backup_contract(self.backup.replace("device-transfer", "invalid"))
        with self.assertRaisesRegex(ValueError, "both backup and device transfer"):
            candidate.backup_contract(self.backup.replace('A: domain="database"', 'A: domain="file"', 1))
        deceptive = self.backup.replace("E: exclude (line=3)", "E: include (line=3)").replace(
            'A: path="."', 'A: path="."\n    E: exclude (line=4)\n      A: domain="file"\n      A: path="."')
        with self.assertRaisesRegex(ValueError, "both backup and device transfer"):
            candidate.backup_contract(deceptive)

    def test_apk_rejects_a_wrong_certificate_fixture_and_bundled_audio(self):
        apk = self.root / self.name
        signer = f"Signer #1 certificate DN: C=US, O=Android, CN=Android Debug\nSigner #1 certificate SHA-256 digest: {self.cert}"
        for name, value in (("classes.dex", b"LocalPlaybackFixture;"), ("res/raw/radio.mp3", b"original fixture")):
            with self.subTest(name=name):
                with zipfile.ZipFile(apk, "w") as output:
                    if name != "classes.dex":
                        output.writestr("classes.dex", b"ordinary fake dex")
                    output.writestr(name, value)
                    output.writestr("META-INF/version-control-info.textproto",
                                    f'repositories {{\n  local_root_path: "$PROJECT_DIR"\n  revision: "{self.commit}"\n}}')
                with patch.object(candidate, "capture", side_effect=[signer]), self.assertRaisesRegex(ValueError, "APK signer"):
                    candidate.inspect_apk(apk, self.root, "b" * 64, self.commit)
                with patch.object(candidate, "capture", side_effect=[signer, self.manifest, self.badging,
                            "  resources\n    resource 0x123 xml/device_only_data\n      () (file) res/private.xml type=XML",
                            self.backup]), \
                        self.assertRaisesRegex(ValueError, "bundled audio"):
                    candidate.inspect_apk(apk, self.root, self.cert, self.commit)

    def test_apk_provenance_bound_to_embedded_signed_revision(self):
        apk = self.root / self.name
        signer = f"Signer #1 certificate DN: C=US, O=Android, CN=Android Debug\nSigner #1 certificate SHA-256 digest: {self.cert}"
        resources = "  resources\n    resource 0x123 xml/device_only_data\n      () (file) res/private.xml type=XML"
        with zipfile.ZipFile(apk, "w") as output:
            output.writestr("classes.dex", b"ordinary fake dex")
            output.writestr("META-INF/version-control-info.textproto",
                            f'repositories {{\n  local_root_path: "$PROJECT_DIR"\n  revision: "{self.commit}"\n}}')
        with patch.object(candidate, "capture", side_effect=[signer, self.manifest, self.badging, resources, self.backup]), \
                self.assertRaisesRegex(ValueError, "embeds a different source revision"):
            candidate.inspect_apk(apk, self.root, self.cert, "2" * 40)

    def test_checksum_rejects_package_byte_changes(self):
        for member in candidate.expected_files(self.commit):
            (self.root / member).write_text("fixture")
        (self.root / candidate.CHECKSUMS).write_text(candidate.checksum_lines(self.root, self.commit))
        (self.root / self.name).write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "checksum"):
            candidate.verify(self.root, self.root, self.commit, self.tree, self.cert)

    def test_matching_checksums_do_not_replace_revision(self):
        for member in candidate.expected_files(self.commit):
            (self.root / member).write_text("fixture")
        (self.root / candidate.PROVENANCE).write_text(json.dumps({"schema": 1, "commit": "3" * 40, "tree": self.tree}))
        (self.root / candidate.CHECKSUMS).write_text(candidate.checksum_lines(self.root, self.commit))
        with self.assertRaisesRegex(ValueError, "reviewed revision"):
            candidate.verify(self.root, self.root, self.commit, self.tree, self.cert)

    def test_matching_checksums_do_not_replace_build_provenance(self):
        for member in candidate.expected_files(self.commit):
            (self.root / member).write_text("fixture")
        expected = {"task": candidate.TASK, "compile_sdk": 36, "android_platform_sha256": "0" * 64,
                    "wrapper_sha256": "0" * 64}
        for build in (None, {**expected, "task": ":app:assembleDebug"}, {**expected, "compile_sdk": 99},
                      {**expected, "android_platform_sha256": "1" * 64}, {**expected, "wrapper_sha256": "1" * 64}):
            with self.subTest(build=build):
                record = {"schema": 1, "commit": self.commit, "tree": self.tree, "distribution": "authorized-tester-only"}
                if build is not None:
                    record["build"] = build
                (self.root / candidate.PROVENANCE).write_text(json.dumps(record))
                (self.root / candidate.CHECKSUMS).write_text(candidate.checksum_lines(self.root, self.commit))
                with patch.object(candidate, "build_metadata", return_value=expected), \
                        self.assertRaisesRegex(ValueError, "trusted verifier toolchain"):
                    candidate.verify(self.root, self.root, self.commit, self.tree, self.cert)

    def test_gradle_sdk_and_jdk_must_match_actual_builder(self):
        sdk, jdk = self.root / "sdk", self.root / "jdk"
        actual = {"androidSdk": str(sdk), "javaHome": str(jdk), "buildTools": candidate.BUILD_TOOLS,
                  "compileSdk": str(candidate.COMPILE_SDK), "gradleVersion": candidate.gradle_settings()[0]}
        candidate.verify_gradle_environment(actual, sdk, jdk)
        for key, wrong in (("androidSdk", self.root / "local-properties-sdk"), ("javaHome", self.root / "gradle-jdk"),
                           ("buildTools", "36.0.0"), ("gradleVersion", "99.0")):
            with self.subTest(key=key), self.assertRaisesRegex(ValueError, "different SDK, JDK"):
                candidate.verify_gradle_environment({**actual, key: str(wrong)}, sdk, jdk)

    def test_no_hosted_packaging_or_existing_destination(self):
        with patch.dict(os.environ, {"GITHUB_ACTIONS": "true"}), self.assertRaisesRegex(ValueError, "local/private"):
            candidate.prepare(self.root / "fresh", self.root, self.commit, self.tree, self.cert, True)
        with patch.dict(os.environ, clear=True), self.assertRaisesRegex(ValueError, "new bundle directory"):
            candidate.prepare(self.root, self.root, self.commit, self.tree, self.cert, True)
