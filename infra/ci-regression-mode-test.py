#!/usr/bin/env python3
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).with_name("ci-regression-mode.py").resolve()
JAVA = Path("backend/src/main/java/com/workdone/backend")
APP = JAVA / "joboffer/analysis/OfferMatchingService.java"
MATCHING = Path("backend/src/test/java/com/workdone/backend/joboffer/matching")
MIGRATION = Path("backend/src/main/resources/db/migration/V10__version_search_configuration.sql")


class RegressionModeTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.repo = Path(directory.name)
        self.event = self.repo / "event.json"
        self.env = {**os.environ, "GIT_AUTHOR_NAME": "Fixture", "GIT_AUTHOR_EMAIL": "fixture@example.test",
                    "GIT_COMMITTER_NAME": "Fixture", "GIT_COMMITTER_EMAIL": "fixture@example.test"}
        self.git("init", "--quiet", "--initial-branch=main")
        self.write(APP)
        self.write(MIGRATION)
        self.base = self.commit("baseline")

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.repo, env=self.env, text=True).strip()

    def write(self, path, text="synthetic\n"):
        target = self.repo / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text)

    def commit(self, message):
        self.git("add", "--all", "--", ".", ":(exclude)event.json")
        self.git("commit", "--quiet", "-m", message)
        return self.git("rev-parse", "HEAD")

    def mode(self, name, event, head):
        self.event.write_text(json.dumps(event))
        return subprocess.check_output([sys.executable, SCRIPT, name, self.event, head], cwd=self.repo, text=True).strip()

    def push_mode(self, head, before=None):
        return self.mode("push", {"ref": "refs/heads/main", "before": self.base if before is None else before, "after": head}, head)

    def test_ordinary_change_in_push_and_pull_request_merge(self):
        self.git("switch", "--quiet", "-c", "topic")
        self.write(APP, "ordinary\n")
        branch = self.commit("ordinary change")
        self.git("switch", "--quiet", "main")
        self.git("merge", "--quiet", "--no-ff", "topic", "-m", "synthetic merge")
        head = self.git("rev-parse", "HEAD")
        event = {"pull_request": {"base": {"sha": self.base}, "head": {"sha": branch}}}
        self.assertEqual(self.mode("pull_request", event, head), "standard")
        self.assertEqual(self.push_mode(head), "standard")
        event["pull_request"]["base"]["sha"] = branch
        self.assertEqual(self.mode("pull_request", event, head), "full")

    def test_local_preview_and_email_documentation_use_standard(self):
        self.write("infra/EMAIL-INGESTION.md")
        for name in ("GmailLeadPreview", "GmailLeadPreviewTest", "GmailLeadPreviewPostgresTest", "LeadProfilePreview"):
            self.write(MATCHING / f"{name}.java")
        self.assertEqual(self.push_mode(self.commit("local preview")), "standard")

    def test_preview_does_not_override_full_regression(self):
        self.write("infra/EMAIL-INGESTION.md")
        self.write(MATCHING / "GmailLeadPreviewPostgresTest.java")
        preview = self.commit("local preview")
        for path in (MIGRATION, JAVA / "joboffer/ingestion/GmailLeadPreviewStore.java",
                     MATCHING / "OtherPostgresTest.java", MATCHING / "other/GmailLeadPreviewPostgresTest.java",
                     "backend/build.gradle.kts", "infra/EMAIL-INGESTION.sh", "unknown/file"):
            with self.subTest(path=path):
                self.git("switch", "--quiet", "--detach", preview)
                self.write(path, "critical change\n")
                self.assertEqual(self.push_mode(self.commit("mixed changes")), "full")

    def test_protects_database_and_workflow_changes(self):
        for path in (MIGRATION, JAVA / "configuration/JdbcConfigurationStore.java",
                     JAVA / "joboffer/orchestration/OfferProcessor.java", "backend/build.gradle.kts",
                     "backend/src/main/resources/application-production.yaml", "infra/test/v9-backfill.sql",
                     "infra/docker-compose.yml", "infra/smoke-test.sh", ".github/workflows/deploy.yml"):
            with self.subTest(path=path):
                self.git("switch", "--quiet", "--detach", self.base)
                self.write(path, "critical change\n")
                self.assertEqual(self.push_mode(self.commit("critical")), "full")

    def test_does_not_miss_renames_deletions_or_earlier_commits(self):
        (self.repo / "docs").mkdir()
        self.git("mv", str(MIGRATION), "docs/old-migration.md")
        moved = self.commit("rename migration")
        self.assertEqual(self.push_mode(moved), "full")
        self.git("switch", "--quiet", "--detach", self.base)
        (self.repo / MIGRATION).unlink()
        self.commit("delete migration")
        self.write(APP, "ordinary last commit\n")
        self.assertEqual(self.push_mode(self.commit("last commit")), "full")

    def test_database_selection(self):
        cases = [
            ("pull_request", {"postgres": "17"}, ["15.4"]),
            ("push", {"postgres": "both"}, ["15.4"]),
            ("schedule", {"postgres": "17"}, ["15.4"]),
            ("workflow_dispatch", {}, ["15.4"]),
            ("workflow_dispatch", {"postgres": "15.4"}, ["15.4"]),
            ("workflow_dispatch", {"postgres": "17"}, ["17"]),
            ("workflow_dispatch", {"postgres": "17-legacy-cache"}, ["17"]),
            ("workflow_dispatch", {"postgres": "both"}, ["15.4", "17"]),
        ]
        for event, inputs, expected in cases:
            with self.subTest(event=event, inputs=inputs):
                self.event.write_text(json.dumps({"inputs": inputs}))
                selected = subprocess.check_output(
                    [sys.executable, SCRIPT, "--postgres", event, self.event], text=True,
                )
                self.assertEqual(json.loads(selected), expected)

    def test_incomplete_diff_and_manual_or_scheduled_events_fall_back_to_full(self):
        self.write(APP, "ordinary\n")
        head = self.commit("ordinary")
        self.assertEqual(self.push_mode(head, "0" * 40), "full")
        self.assertEqual(self.push_mode(head, "1" * 40), "full")
        self.assertEqual(self.mode("push", {}, head), "full")
        self.assertEqual(self.mode("schedule", {}, head), "full")
        self.assertEqual(self.mode("workflow_dispatch", {}, head), "full")


if __name__ == "__main__":
    unittest.main()
