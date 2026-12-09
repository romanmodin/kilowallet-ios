"""Run offline with PR79 run JSON, reports artifact JSON and reports ZIP, in that order."""
import json
import sys
import unittest
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
from verify_reports import APP, check_xml, expected, verify

run_path, art_path, archive = map(Path, sys.argv[1:])
run = json.loads(run_path.read_text())
art = json.loads(art_path.read_text())
target = APP + "PublisherKiloswapRecordTest.xml"


class ReportTests(unittest.TestCase):
    def test_real_report(self):
        result = verify(79, run, art, archive)
        self.assertEqual((306, 19, False), (result["simulatorCases"], result["roundCases"], result["signingAllowed"]))

    def test_reject_replay(self):
        for wrong in (dict(run, run_attempt=2), dict(run, pull_requests=[]), dict(run, head_sha="0"*40)):
            with self.assertRaises(ValueError):
                verify(79, wrong, art, archive)
        with self.assertRaises(ValueError):
            verify(81, run, art, archive)

    def test_reject_bad_digest(self):
        with self.assertRaises(ValueError):
            verify(79, run, dict(art, digest="sha256:"+"0"*64), archive)

    def test_old_cases_cannot_qualify_removal_guard(self):
        with zipfile.ZipFile(archive) as z:
            for path in (target, APP+"WalletModelTest.xml"):
                with self.assertRaises(ValueError):
                    check_xml(z.read(path), path, expected(81)[path])

    def test_reject_skip_duplicate_and_failure_even_with_green_totals(self):
        with zipfile.ZipFile(archive) as z:
            raw = z.read(target)
        for mode in ("skipped", "failure", "duplicate"):
            suite = ET.fromstring(raw)
            c = suite.find("testcase[@name='backupsRequireSettledReadableSwaps[iosX64]']")
            if mode == "duplicate":
                c.set("name", next(x.get("name") for x in suite.findall("testcase") if x is not c))
            else:
                ET.SubElement(c, mode)
            with self.assertRaises(ValueError):
                check_xml(ET.tostring(suite), target, expected(79)[target])


if __name__ == "__main__":
    unittest.main(argv=[sys.argv[0]])
