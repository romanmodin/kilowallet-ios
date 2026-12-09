"""Run against a verified #80 API capture. Mutate only temporary copies."""
import json
from pathlib import Path
import shutil
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
from verify_device import check

SOURCE = Path(sys.argv.pop(1))


class DeviceEvidence(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for name in ["80.log", "80-run.json", "80-jobs.json", "80-commit.json", "80-reports.json",
                     "80-reports.zip", "80-release-build-log.zip", "80-release-build-log.json"]:
            shutil.copyfile(SOURCE / name, self.root / name)

    def mutate(self, name, fn):
        p = self.root / ("80-" + name + ".json")
        data = json.loads(p.read_bytes())
        fn(data)
        p.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            check(80, self.root)

    def test_control(self):
        self.assertFalse(check(80, self.root)["signingAllowed"])

    def test_other_tree(self):
        self.mutate("commit", lambda c: c["tree"].update(sha="0" * 40))

    def test_other_base(self):
        self.mutate("commit", lambda c: c["parents"][0].update(sha="0" * 40))

    def test_wrong_attempt(self):
        self.mutate("jobs", lambda j: j["jobs"][0].update(run_attempt=2))

    def test_skipped_device(self):
        def skip(j):
            for s in j["jobs"][0]["steps"]:
                if s["name"].startswith("Build Release"):
                    s["conclusion"] = "skipped"
        self.mutate("jobs", skip)

    def test_substituted_log(self):
        self.mutate("release-build-log", lambda a: a["workflow_run"].update(id=1))

    def test_missing_engine(self):
        log = self.root / "80.log"
        log.write_bytes(log.read_bytes().replace(b"Lndmobile.xcframework ", b"Other.xcframework "))
        with self.assertRaisesRegex(ValueError, "engine receipts"):
            check(80, self.root)

    def test_skipped_runtime(self):
        def skip(j):
            for step in j["jobs"][0]["steps"]:
                if step["name"] == "Verify live native engine outcomes":
                    step["conclusion"] = "skipped"
        self.mutate("jobs", skip)

    def test_changed_archive(self):
        with (self.root / "80-release-build-log.zip").open("ab") as f:
            f.write(b"extra")
        with self.assertRaises(ValueError):
            check(80, self.root)


if __name__ == "__main__":
    unittest.main()
