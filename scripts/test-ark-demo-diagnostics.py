import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("summary", Path(__file__).with_name("ark-demo-diagnostics.py"))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

class ArkDemoDiagnosticsTest(unittest.TestCase):
    def test_only_reads_demo_tail_and_emits_fixed_markers(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t) / "Library/Application Support/ark"
            demo = root / "demo"
            demo.mkdir(parents=True)
            (root / "debug.log").write_text("connection refused")
            (root / "other-wallet").mkdir()
            (root / "other-wallet/debug.log").write_text("gateway timeout")
            (demo / "debug.log").write_bytes(b"DNS " + b"x" * module.LIMIT + b" private-fixture HTTP 504 TLS")
            self.assertEqual(module.summarize(t), {"state":"read", "bytesExamined":module.LIMIT,"markers":["http-504","tls"]})

    def test_missing_empty_and_links(self):
        with tempfile.TemporaryDirectory() as t:
            demo = Path(t) / "Library/Application Support/ark/demo"
            demo.mkdir(parents=True)
            log = demo / "debug.log"
            self.assertEqual(module.summarize(t)["state"], "unavailable")
            log.touch()
            self.assertEqual(module.summarize(t), {"state":"read","bytesExamined":0,"markers":[]})
            log.unlink()
            (demo.parent / "private.log").write_text("gateway timeout")
            log.symlink_to(demo.parent / "private.log")
            self.assertEqual(module.summarize(t)["state"], "unavailable")
            log.unlink()
            demo.rename(demo.parent / "other-wallet")
            demo.symlink_to(demo.parent / "other-wallet", target_is_directory=True)
            (demo.parent / "other-wallet/debug.log").write_text("gateway timeout")
            self.assertEqual(module.summarize(t)["state"], "unavailable")

if __name__ == "__main__":
    unittest.main()
