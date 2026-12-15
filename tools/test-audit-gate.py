#!/usr/bin/env python3
"""Fail-closed release gate tests using only disposable local Git repositories."""
from pathlib import Path
import os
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
            "AUDIT_STATUS: PASS", "WHOLE_APP_REAUDIT: VERIFIED", "OPEN_BLOCKING_FINDINGS: 0",
            "RUNTIME_EVIDENCE: VERIFIED", "VISUAL_EVIDENCE: VERIFIED",
            "REGRESSION_EVIDENCE: VERIFIED", "DATE_REPAIR_ACCEPTANCE: VERIFIED",
            "BURST_UNGROUP_ACCEPTANCE: VERIFIED", "AUDITED_SOURCE_COMMIT: " + self.source,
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

    def test_release_ref_must_match_current_main_and_intent(self):
        self.result(self.pass_text, 0)
        head = self.git("rev-parse", "HEAD").strip()
        self.git("update-ref", "refs/remotes/origin/main", head)
        for event, ref, sha, expected in (
            ("push", "refs/heads/ci-release", head, 0),
            ("workflow_dispatch", "refs/heads/main", head, 0),
            ("push", "refs/heads/main", head, 1),
            ("workflow_dispatch", "refs/heads/ci-release", head, 1),
            ("pull_request", "refs/heads/ci-release", head, 1),
            ("push", "refs/heads/ci-release", self.source, 1),
            ("push", "refs/heads/ci-release", "", 1),
        ):
            with self.subTest(event=event, ref=ref, sha=sha):
                self.release_ref(event, ref, sha, expected)
        self.git("update-ref", "refs/remotes/origin/main", self.source)
        self.release_ref("push", "refs/heads/ci-release", head, 1)
        self.git("update-ref", "-d", "refs/remotes/origin/main")
        self.release_ref("push", "refs/heads/ci-release", head, 1)

    def release_ref(self, event, ref, sha, expected):
        env = dict(os.environ, GITHUB_EVENT_NAME=event, GITHUB_REF=ref, GITHUB_SHA=sha)
        result = subprocess.run(["bash", str(SCRIPT), "--release-ref"], cwd=self.root,
                                env=env, capture_output=True, text=True)
        self.assertEqual(result.returncode, expected, result.stdout + result.stderr)

    def test_pending_or_duplicate_directive_never_passes(self):
        self.result(self.pass_text.replace("AUDIT_STATUS: PASS", "AUDIT_STATUS: PENDING"), 1)
        self.result(self.pass_text + "AUDIT_STATUS: PENDING\n", 1)
        self.result(self.pass_text + "AUDIT_STATUS: PASS\n", 1)
        self.result(self.pass_text + "AUDITED_SOURCE_COMMIT: invalid\n", 1)
        self.result(self.pass_text.replace("OPEN_BLOCKING_FINDINGS: 0", "OPEN_BLOCKING_FINDINGS: 1"), 1)

    def test_post_ci_whole_app_reaudit_is_mandatory(self):
        for text in (
            self.pass_text.replace("WHOLE_APP_REAUDIT: VERIFIED\n", ""),
            self.pass_text.replace("WHOLE_APP_REAUDIT: VERIFIED", "WHOLE_APP_REAUDIT: PENDING"),
            self.pass_text + "WHOLE_APP_REAUDIT: VERIFIED\n",
            self.pass_text + "WHOLE_APP_REAUDIT: PENDING\n",
        ):
            with self.subTest(text=text):
                self.result(text, 1)

    def test_both_physical_features_are_mandatory(self):
        for key in ("DATE_REPAIR_ACCEPTANCE", "BURST_UNGROUP_ACCEPTANCE"):
            verified = key + ": VERIFIED\n"
            pending = key + ": PENDING\n"
            for text in (self.pass_text.replace(verified, ""),
                         self.pass_text.replace(verified, pending),
                         self.pass_text + verified,
                         self.pass_text + pending):
                with self.subTest(key=key, text=text):
                    self.result(text, 1)
        self.result(self.pass_text.replace("DATE_REPAIR_ACCEPTANCE: VERIFIED\n", "")
                    .replace("BURST_UNGROUP_ACCEPTANCE: VERIFIED\n", ""), 1)

    def test_changed_input_or_missing_source_never_passes(self):
        self.result(self.pass_text.replace(self.source, "0" * 40), 1)
        (self.root / "app/input.txt").write_text("changed after sign-off")
        self.result(self.pass_text, 1)

if __name__ == "__main__":
    unittest.main()
