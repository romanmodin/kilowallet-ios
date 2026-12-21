"""Synthetic provenance checks. No workflow results or receipts are generated."""
import runpy
import unittest
from pathlib import Path

verify = runpy.run_path(str(Path(__file__).with_name("check-checkout.py")))["verify"]

class CheckoutTests(unittest.TestCase):
    def setUp(self):
        owner = {"id": 99, "full_name": "romanmodin/kilowallet-ios"}
        self.pr = dict(number=123, base=dict(repo=owner, sha="base"), head=dict(repo=owner, sha="head"))
        self.run = dict(repository=owner, head_repository=owner, path=".github/workflows/ios.yml",
                        id=1, run_attempt=1, event="pull_request", conclusion="success",
                        status="completed", head_sha="head", pull_requests=[self.pr])
        names = ["Test interrupted node imports on a temporary filesystem", "Unit tests (JVM and iOS simulator)", "Check native tests actually ran on the Intel simulator",
                 "Require asynchronous round and signed reservation regressions",
                 "Boot a simulator, launch the app and take screenshots", "Verify live native engine outcomes",
                 "Build Release for iphoneos without signing","Record finalized qualification artifacts"]
        self.job = dict(id=2, run_id=1, run_attempt=1, head_sha="head", conclusion="success",
                        status="completed", steps=[dict(name=n, conclusion="success") for n in names])
        self.commit = dict(sha="a"*40, parents=[dict(sha="base"), dict(sha="head")], tree=dict(sha="tree"))
        self.log = "\n".join(["##[group]Run actions/checkout@v4", "[command]/usr/bin/git log -1 --format=%H",
                              "a"*40, "##[group]Run actions/setup-java@v4"])

    def check(self):
        return verify(self.run, self.job, self.commit, self.log, "base", "head", "tree", 1, 1, 2)

    def test_valid(self):
        self.assertEqual(self.check(), "a"*40)

    def test_wrong_pr(self):
        self.pr["number"] = 88
        self.assertRaises(ValueError, self.check)

    def test_partial_job(self):
        self.job["status"] = "in_progress"
        self.assertRaises(ValueError, self.check)

    def test_other_attempt(self):
        self.job["run_attempt"] = 2
        self.assertRaises(ValueError, self.check)

    def test_skipped_or_duplicate_step(self):
        for step in self.job["steps"][:]:
            step["conclusion"] = "skipped"
            self.assertRaises(ValueError, self.check)
            step["conclusion"] = "success"
            self.job["steps"].append(step)
            self.assertRaises(ValueError, self.check)
            self.job["steps"].pop()

    def test_wrong_checkout(self):
        self.log = self.log.replace("a"*40, "b"*40)
        self.assertRaises(ValueError, self.check)

    def test_changed_tree(self):
        self.commit["tree"]["sha"] = "other"
        self.assertRaises(ValueError, self.check)
