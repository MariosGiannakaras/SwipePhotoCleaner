#!/usr/bin/env python3
"""Fail-closed release gate tests using only disposable local Git repositories."""
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("check-audit-gate.sh").resolve()

class AuditGateTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.git("init", "-q")
        self.git("config", "user.name", "Synthetic gate test")
        self.git("config", "user.email", "synthetic@example.invalid")
        (self.root / "app").mkdir()
        (self.root / "app/input.txt").write_text("audited")
        self.commit("source")
        self.source = self.git("rev-parse", "HEAD").strip()
        self.report = self.root / "AUDIT.md"
        self.pass_text = "\n".join((
            "AUDIT_STATUS: PASS", "OPEN_BLOCKING_FINDINGS: 0",
            "RUNTIME_EVIDENCE: VERIFIED", "VISUAL_EVIDENCE: VERIFIED",
            "REGRESSION_EVIDENCE: VERIFIED", "AUDITED_SOURCE_COMMIT: " + self.source,
        )) + "\n"

    def git(self, *args):
        return subprocess.run(["git", *args], cwd=self.root, check=True,
                              capture_output=True, text=True).stdout

    def commit(self, message):
        self.git("add", ".")
        self.git("commit", "-qm", message)

    def result(self, text, code):
        self.report.write_text(text)
        self.commit("audit evidence")
        result = subprocess.run(["bash", str(SCRIPT)], cwd=self.root,
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, code, result.stdout + result.stderr)

    def test_exact_pass_and_document_only_change(self):
        self.result(self.pass_text, 0)
        self.result(self.pass_text + "Historical notes\n", 0)

    def test_pending_or_duplicate_directive_never_passes(self):
        self.result(self.pass_text.replace("AUDIT_STATUS: PASS", "AUDIT_STATUS: PENDING"), 1)
        self.result(self.pass_text + "AUDIT_STATUS: PENDING\n", 1)
        self.result(self.pass_text + "AUDIT_STATUS: PASS\n", 1)
        self.result(self.pass_text + "AUDITED_SOURCE_COMMIT: invalid\n", 1)
        self.result(self.pass_text.replace("OPEN_BLOCKING_FINDINGS: 0", "OPEN_BLOCKING_FINDINGS: 1"), 1)

    def test_changed_input_or_missing_source_never_passes(self):
        self.result(self.pass_text.replace(self.source, "0" * 40), 1)
        (self.root / "app/input.txt").write_text("changed after sign-off")
        self.result(self.pass_text, 1)

if __name__ == "__main__":
    unittest.main()
