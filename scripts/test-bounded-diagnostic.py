"""Only disposable subprocesses and fixtures; no simulator, node, or wallet."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
HELPER = ROOT / "scripts/bounded-diagnostic.py"


class DiagnosticTimeoutTest(unittest.TestCase):
    def invoke(self, argv, seconds=5):
        return subprocess.run([sys.executable, str(HELPER), "1", *argv],
                              capture_output=True, text=True, timeout=seconds)

    def test_finished_command_preserves_output_and_failure(self):
        result = self.invoke(["sh", "-c", "echo fixture; exit 19"])
        self.assertEqual((result.stdout, result.returncode), ("fixture\n", 19))
        self.assertEqual(result.stderr, "")

    def test_hung_command_and_child_cannot_hold_diagnostic_output_open(self):
        # Both retain the stdout pipe; killing only the parent would hang communicate().
        result = self.invoke(["sh", "-c", "sleep 60 & echo started; wait"])
        self.assertEqual(result.stdout, "started\n")
        self.assertEqual(result.returncode, 124)
        self.assertIn("exceeded 1s", result.stderr)

    def test_readiness_failure_survives_a_hung_system_log(self):
        script = (ROOT / "scripts/ci-screenshots.sh").read_text()
        start = script.index("capture_failure_diagnostics()")
        body = script[start:script.index("\nn=0", start)]
        with tempfile.TemporaryDirectory() as d:
            tmp = Path(d)
            for directory in ["scripts", "Documents", "screenshots-logs", "frames"]:
                (tmp / directory).mkdir()
            (tmp / "scripts/bounded-diagnostic.py").symlink_to(HELPER)
            (tmp / "screenshots-logs/ln-live.launch").touch()
            fake = tmp / "xcrun"
            fake.write_text('#!/bin/sh\ncase "$2" in io) touch "$5";; spawn) sleep 60 & wait;; *) exit 1;; esac\n')
            fake.chmod(0o755)
            # Shorten only the log collection budget for this fixture.
            original = 'scripts/bounded-diagnostic.py 30 xcrun simctl spawn'
            self.assertEqual(body.count(original), 1)
            body = body.replace(original, original.replace("30", "1"))
            cmd = ("set -eu\nDATA=$PWD; OUT=frames; name=ln-live; screen=ln-live; base=ln-live;"
                   " UDID=fixture; BUNDLE=fixture\n" + body +
                   "\ncapture_failure_diagnostics readiness\nexit 17\n")
            r = subprocess.run(["bash", "-c", cmd], cwd=tmp, timeout=5,
                               env={**os.environ, "PATH": str(tmp) + ":" + os.environ["PATH"]})
            self.assertEqual(r.returncode, 17)
            self.assertTrue((tmp / "frames/readiness-failed-ln-live.png").is_file())
            self.assertIn("phase=readiness", (tmp / "screenshots-logs/ln-live.readiness.snapshot.txt").read_text())
            self.assertIn("exceeded 1s", (tmp / "screenshots-logs/ln-live.readiness.system.log").read_text())


if __name__ == "__main__":
    unittest.main()
