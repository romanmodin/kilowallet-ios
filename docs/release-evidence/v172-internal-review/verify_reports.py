"""Offline evidence check only. Use trusted GitHub API metadata, not JSON from the artifact."""
import hashlib
import json
import sys
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

HERE = Path(__file__).resolve().parent
REPO = "romanmodin/kilowallet-ios"
APP = "app/build/test-results/iosX64Test/TEST-com.kilombino.kilowallet.app."
PINS = json.loads((HERE / "candidate.json").read_text())


def require(ok, message):
    if not ok:
        raise ValueError(message)


def expected(pr):
    raw = (HERE / "baseline.json").read_bytes()
    require(hashlib.sha256(raw).hexdigest() == PINS["baselineSHA256"], "baseline changed")
    cases = json.loads(raw)
    swaps = cases[APP + "PublisherKiloswapRecordTest.xml"]
    if pr >= 79:
        swaps.append("backupsRequireSettledReadableSwaps[iosX64]")
    if pr >= 80:
        swaps.append("busySwapStoreCannotQueueWalletRemoval[iosX64]")
        cases[APP + "WalletModelTest.xml"].append("pendingSwapPreventsSeedRemovalUntilSettled[iosX64]")
    return cases


def check_xml(raw, path, names):
    suite = ET.fromstring(raw)
    cls = Path(path).name[5:-4]
    cases = suite.findall("testcase")
    require(suite.tag == "testsuite" and suite.get("name") == cls, "wrong suite: " + path)
    require(int(suite.attrib["tests"]) == len(cases), "incorrect count: " + path)
    require(all(int(suite.attrib[k]) == 0 for k in ("skipped", "errors", "failures")), path)
    require(all(c.get("classname") == cls and c.get("status", "run") == "run"
                and not any(c.find(k) is not None for k in ("skipped", "failure", "error"))
                for c in cases), "nonpassing case: " + path)
    require(sorted(c.attrib["name"] for c in cases) == sorted(names), "case list mismatch: " + path)


def verify(pr, run, art, archive):
    pin = PINS["runs"][str(pr)]
    require(run["repository"]["full_name"] == REPO and run["event"] == "pull_request"
            and run["path"] == ".github/workflows/ios.yml", "wrong workflow")
    require(run["id"] == pin["run"] and run["head_sha"] == pin["source"]
            and run["run_attempt"] == pin["attempt"], "wrong revision or attempt")
    require(any(p["number"] == pr and p["head"]["sha"] == pin["source"]
                and p["base"]["sha"] == pin["base"] for p in run["pull_requests"]), "wrong PR or base")
    w = art["workflow_run"]
    require(w["id"] == pin["run"] and w["head_sha"] == pin["source"]
            and w["repository_id"] == w["head_repository_id"] == run["repository"]["id"]
            and art["name"] == "reports" and art["expired"] is False, "wrong artifact")
    require(archive.stat().st_size == art["size_in_bytes"] and
            "sha256:" + hashlib.sha256(archive.read_bytes()).hexdigest() == art["digest"], "wrong ZIP")
    suites = expected(pr)
    with zipfile.ZipFile(archive) as z:
        paths = z.namelist()
        require(len(paths) == len(set(paths)), "duplicate entries")
        require(sum(f.file_size for f in z.infolist()) < 256 * 1024**2, "unexpected report size")
        require(z.testzip() is None, "CRC error")
        native = {n for n in paths if "/test-results/iosX64Test/" in n and n.endswith(".xml")}
        require(native == {n for n in suites if "/iosX64Test/" in n}, "unexpected native suite set")
        for path, names in suites.items():
            check_xml(z.read(path), path, names)
    return dict(pr=pr, source=pin["source"], artifact=art["id"], digest=art["digest"],
                simulatorCases=sum(len(suites[n]) for n in native),
                roundCases=sum(len(suites[n]) for n in suites.keys() - native),
                runConclusion=run["conclusion"], signingAllowed=False)


if __name__ == "__main__":
    number, run_file, artifact_file, zip_file = sys.argv[1:]
    print(json.dumps(verify(int(number), json.loads(Path(run_file).read_text()),
                            json.loads(Path(artifact_file).read_text()), Path(zip_file))))
