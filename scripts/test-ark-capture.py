"""Exercise the simulator marker loop with synthetic files, without booting a device."""
from pathlib import Path
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("ci-screenshots.sh").read_text()
CLEAN = next(line for line in SCRIPT.splitlines() if "rm -f" in line and "failure-ark-activation" in line)
LOOP = SCRIPT[SCRIPT.index("  for i in $(seq 1 $limit)"):SCRIPT.index("  capture_restore_trace\n  sleep 3")]

class ArkCaptureTest(unittest.TestCase):
    def run_case(self, base="ark-live", fail=False, ready=False):
        with tempfile.TemporaryDirectory() as tmp:
            docs = Path(tmp) / "Documents"
            docs.mkdir()
            (docs / "kw-ready-failure-ark-activation").touch()  # previous run
            (docs / "kw-demo-selected").write_text(base)
            script = """
set -eu
DATA=$1
base=$2
screen=$2
limit=2
failures=0
capture_failure_diagnostics() { echo "capture:$1"; }
sleep() { :; }
""" + CLEAN + """
if [ "$3" = 1 ]; then touch "$DATA/Documents/kw-ready-failure-ark-activation"; fi
if [ "$4" = 1 ]; then touch "$DATA/Documents/kw-ready-$base"; fi
for fixture in first second; do
  if [ "$fixture" = second ]; then echo "next screen"; continue; fi
""" + LOOP + """
  echo "normal capture"
done
""" + SCRIPT.splitlines()[-1]
            return subprocess.run(["bash", "-c", script, "test", tmp, base, str(int(fail)), str(int(ready))],
                                  text=True, capture_output=True)

    def test_stale_failure_cleared_and_current_readiness_required(self):
        self.assertEqual(self.run_case(ready=True).returncode, 0)
        result = self.run_case()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("capture:readiness", result.stdout)

    def test_current_activation_failure_wins_even_with_ready_file(self):
        for ready in (False, True):
            result = self.run_case(fail=True, ready=ready)
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("capture:activation", result.stdout)
            self.assertNotIn("ready after", result.stdout)
            self.assertNotIn("normal capture", result.stdout)
            self.assertIn("next screen", result.stdout)

    def test_other_screens_ignore_ark_marker(self):
        self.assertEqual(self.run_case(base="restore", fail=True, ready=True).returncode, 0)

if __name__ == "__main__":
    unittest.main()
