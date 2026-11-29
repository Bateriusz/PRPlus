"""Local, deterministic checks of the CI evidence gate (no SDK or network)."""

from pathlib import Path
import hashlib
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib


SCRIPT = Path(__file__).with_name("android-report.py").resolve()


class EvidenceGate(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.repo = Path(temporary.name)
        self.evidence = self.repo / "evidence"
        self.evidence.mkdir()
        self.xml = self.repo / "app/build/outputs/androidTest-results/connected/debug"
        self.xml.mkdir(parents=True)

    def report(self, rc, phase="gradle-instrumentation"):
        return subprocess.run(
            [sys.executable, str(SCRIPT),
             "instrumentation", str(self.evidence), phase, str(rc)],
            cwd=self.repo, text=True, capture_output=True, check=False,
        )

    def xml_case(self, klass="pl.prplus.archive.Example", body=""):
        (self.xml / "TEST-device.xml").write_text(
            f'<testsuite><testcase name="smoke" classname="{klass}">{body}</testcase></testsuite>',
            encoding="utf-8",
        )

    def test_staged_debug_apk_has_reproducible_sha256(self):
        apk = self.repo / "app/build/outputs/apk/debug/app-debug.apk"
        apk.parent.mkdir(parents=True)
        payload = b"synthetic apk fixture"
        apk.write_bytes(payload)
        subprocess.run([sys.executable, str(SCRIPT), "build", str(self.evidence), "finished", "1"],
                       cwd=self.repo, capture_output=True, check=False)
        self.assertEqual((self.evidence / "apk/app-debug.apk.sha256").read_text(),
                         f"{hashlib.sha256(payload).hexdigest()}  app-debug.apk\n")

    def test_actual_case_can_pass(self):
        self.xml_case()
        result = self.report(0)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("application_test_cases=1", result.stdout)
        self.assertTrue((self.evidence / "junit-xml/TEST-device.xml").is_file())

    def test_no_or_skipped_tests_are_not_green(self):
        self.assertNotEqual(self.report(0).returncode, 0)
        self.xml_case(body="<skipped/>")
        result = self.report(0)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("NO APPLICATION TEST RESULTS", result.stdout)

    def test_failed_case_has_specific_attribution(self):
        self.xml_case(body="<failure>deliberate evidence fixture</failure>")
        result = self.report(17)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("command_exit_code=17", result.stdout)
        self.assertIn("failed_test=pl.prplus.archive.Example.smoke", result.stdout)

    def test_runner_failure_is_not_an_application_failure(self):
        self.xml_case("com.android.tools.utp.DeviceUnavailable", "<error/>")
        result = self.report(1)
        self.assertIn("RUNNER, DEVICE OR GRADLE FAILURE", result.stdout)
        self.assertNotIn("failed_test=", result.stdout)

    def test_symlink_is_not_uploaded(self):
        private = self.repo / "not-evidence.xml"
        private.write_text("<not-evidence/>", encoding="utf-8")
        (self.xml / "TEST-leaked.xml").symlink_to(private)
        self.assertNotEqual(self.report(0).returncode, 0)
        self.assertFalse((self.evidence / "junit-xml/TEST-leaked.xml").exists())


    def test_stale_failed_application_xml_does_not_blame_test_before_kvm(self):
        self.xml_case(body="<failure>old application failure</failure>")
        result = self.report(6, "kvm")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("INFRASTRUCTURE FAILURE", result.stdout)
        self.assertIn("application_test_cases=0", result.stdout)
        self.assertNotIn("failed_test=", result.stdout)
        self.assertFalse((self.evidence / "junit-xml").exists())

    def test_missing_ui_evidence_retains_passed_application_xml(self):
        self.xml_case()
        result = self.report(1, "ui-evidence")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("MISSING OR INVALID UI SCREENSHOT EVIDENCE", result.stdout)
        self.assertIn("application_test_cases=1", result.stdout)
        self.assertTrue((self.evidence / "junit-xml/TEST-device.xml").is_file())
        self.assertNotIn("failed_test=", result.stdout)

    def test_success_requires_each_ui_image_including_the_one_tap_result(self):
        self.xml_case()
        directory = self.evidence / "ui-screenshots"
        directory.mkdir()

        def chunk(kind, body):
            content = kind + body
            return struct.pack(">I", len(body)) + content + struct.pack(">I", zlib.crc32(content))

        png = (b"\x89PNG\r\n\x1a\n" +
               chunk(b"IHDR", struct.pack(">2I5B", 1, 1, 8, 2, 0, 0, 0)) +
               chunk(b"IDAT", zlib.compress(b"\x00\x00\x00\x00")) + chunk(b"IEND", b""))
        for name in ("home.png", "startup-directory-index.png", "startup-home-episode-index.png", "link-preview.png", "programme-complete.png", "player.png", "mini-player.png"):
            (directory / name).write_bytes(png)
        # The other valid frames cannot substitute for the selected-programme result.
        self.assertNotEqual(self.report(0, "finished").returncode, 0)
        selected = directory / "selected-programme-source.png"
        selected.write_bytes(png[:-1])
        self.assertNotEqual(self.report(0, "finished").returncode, 0)
        selected.write_bytes(png)
        self.assertEqual(self.report(0, "finished").returncode, 0)
        (directory / "home.png").write_bytes(png[:-1])
        self.assertNotEqual(self.report(0, "finished").returncode, 0)

    def test_previous_pass_xml_cannot_make_new_empty_run_green(self):
        self.xml_case()
        self.assertEqual(self.report(0).returncode, 0)
        result = subprocess.run(
            [sys.executable, str(SCRIPT), "prepare", "instrumentation", str(self.evidence)],
            cwd=self.repo, text=True, capture_output=True, check=False,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(self.xml.exists())
        self.assertFalse((self.evidence / "junit-xml").exists())
        self.assertEqual(len(list(self.repo.glob("prplus-previous-*/**/TEST-device.xml"))), 2)
        result = self.report(0, "finished")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("NO APPLICATION TEST RESULTS", result.stdout)
