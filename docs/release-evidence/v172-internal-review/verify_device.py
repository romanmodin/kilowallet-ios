"""Validate the unsigned device build using separately collected publisher API responses."""
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from verify_reports import PINS, require, verify


def check(pr, root):
    pin = PINS["runs"][str(pr)]
    def path(name):
        return root / f"{pr}-{name}"
    def read(name):
        return json.loads(path(name + ".json").read_bytes())
    run = read("run")
    result = verify(pr, run, read("reports"), path("reports.zip"))
    job, = read("jobs")["jobs"]
    require(job["run_id"] == run["id"] and job["run_attempt"] == run["run_attempt"]
            and job["head_sha"] == pin["source"] and
            all(x["status"] == "completed" and x["conclusion"] == "success"
                for x in (job, run)), "incomplete or mismatched run/job")
    step, = [s for s in job["steps"] if s["name"] == "Build Release for iphoneos without signing"]
    require(step["conclusion"] == "success" and step["status"] == "completed", "device step")
    log = (root / f"{pr}.log").read_bytes()
    # Check what the job actually fetched as well as the offline intake archives.
    engines = re.findall(rb"(?m)^\S+ (\w+\.xcframework) ([0-9a-f]{64}) \([^)\r\n]+\)\r?$", log)
    expected = sorted((e["innerPath"][:-4].encode(), e["releaseFileSHA256"].encode())
                      for e in PINS["engines"].values())
    require(sorted(engines) == expected, "unexpected engine receipts")
    for name in ("Unit tests (JVM and iOS simulator)", "Verify live native engine outcomes"):
        required, = [s for s in job["steps"] if s["name"] == name]
        require(required["conclusion"] == "success", name)
    checkout, = re.findall(rb"(?m)^\S+ \[command\][^\r\n]*?/git log -1 --format=%H\r?\n\S+ ([0-9a-f]{40})\r?$", log)
    c = read("commit")
    require(c["sha"] == checkout.decode() and c["tree"]["sha"] == pin["tree"]
            and [p["sha"] for p in c["parents"]] == [pin["base"], pin["source"]], "merge mismatch")
    art = read("release-build-log")
    w = art["workflow_run"]
    require(w["id"] == run["id"] and w["head_sha"] == pin["source"]
            and w["repository_id"] == w["head_repository_id"] == run["repository"]["id"]
            and art["name"] == "release-build-log" and art["expired"] is False, "log provenance")
    blob = path("release-build-log.zip").read_bytes()
    require(len(blob) == art["size_in_bytes"] and
            "sha256:" + hashlib.sha256(blob).hexdigest() == art["digest"], "log ZIP digest")
    with zipfile.ZipFile(path("release-build-log.zip")) as z:
        require(z.namelist() == ["xcodebuild-release.log"] and
                z.infolist()[0].file_size < 64 * 1024**2, "unexpected log contents")
        raw = z.read("xcodebuild-release.log")
    require(all(s in raw for s in (b"-configuration Release -sdk iphoneos ", b"CODE_SIGNING_ALLOWED=NO",
                                   b"normal arm64", b"Release-iphoneos/Kilowallet.app"))
            and b"** BUILD FAILED **" not in raw and raw.rstrip().endswith(b"** BUILD SUCCEEDED **"),
            "missing successful unsigned device build")
    return dict(result, run=run["id"], attempt=run["run_attempt"], job=job["id"],
                checkout=c["sha"], tree=c["tree"]["sha"], jobLogSHA256=hashlib.sha256(log).hexdigest(),
                releaseLog=art["id"], releaseDigest=art["digest"], physicalDeviceTested=False)


if __name__ == "__main__":
    print(json.dumps(check(int(sys.argv[1]), Path(sys.argv[2])), indent=2))
