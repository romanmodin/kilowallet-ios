"""Read-only qualification of the archived, authenticated PR129 native CI inputs."""
import collections
import hashlib
import io
import json
import re
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from PIL import Image

HEAD = "8214a0bb507942ea9c50ba45f15e9eef5eb0f150"
BASE = "57f5af8e9c589c069d5ad27c4f271baaa70bdb4f"
MERGE = "11c46d82c2e386db0a322347687b0414ce557ce4"
TREE = "9442ef35ae4026d309830b805c3f62c1f0097ce4"
RUN, ATTEMPT, JOB = 52442697123, 1, 162229429469
EVIDENCE = "caa389901a8a0b53dec34cfd9cc220ce72615d94f62a2540028cb09ecd0e3914"
ARTIFACTS = {
    "reports": (18119253056, "bb53c1d5267af8eed6ae171769ca2b9b4787d1f17513fdd5ed87bf29a821ff2e"),
    "screenshots": (18120685368, "fc2b674c76c1498a6ebfee4abc776f7edd6e78ccedb9c437f5e8b26871197763"),
    "release-build-log": (18122199206, "52be267ad0482bb94f99370b454534064f7a6efa141d9461152e9d7dd922ffe0"),
}
EXPECTED = {"app-desktop": 169, "app-ios": 141, "core-ios": 134, "core-jvm": 278}
STEPS = (
    "Select supported Xcode", "Prepare exact disposable screenshot simulator",
    "Test interrupted node imports on a temporary filesystem",
    "Test native runtime evidence checker", "Unit tests (JVM and iOS simulator)",
    "Check native tests actually ran on the Intel simulator",
    "Require asynchronous round and signed reservation regressions",
    "Boot a simulator, launch the app and take screenshots",
    "Verify live native engine outcomes", "Build Release for iphoneos without signing",
    "Record finalized qualification artifacts",
)

def need(condition, message):
    if not condition:
        raise ValueError(message)

def digest(data):
    return hashlib.sha256(data).hexdigest()

def json_read(data):
    def pairs(items):
        output = {}
        for k, v in items:
            need(k not in output, "duplicate JSON key")
            output[k] = v
        return output
    return json.loads(data, object_pairs_hook=pairs)

def members(z):
    names = z.namelist()
    need(len(names) == len(set(names)), "duplicate ZIP member")
    need(all(not n.startswith("/") and ".." not in n.split("/") for n in names), "ZIP path")
    return set(names)

def log_lines(raw):
    return [re.sub(r"^\ufeff?\d{4}-\d\d-\d\dT[0-9:.]+Z ", "", s)
            for s in raw.decode("utf-8").splitlines() if "\x1b[36;1m" not in s]

def migration_results(raw, required):
    counters = collections.Counter()
    cases = {}
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        for name in sorted(members(z)):
            if not name.endswith(".xml") or "/test-results/" not in name:
                continue
            part = name.split("/")
            category = (part[0], part[3])
            category = {("app", "desktopTest"): "app-desktop",
                        ("app", "iosX64Test"): "app-ios",
                        ("core", "iosX64Test"): "core-ios",
                        ("core", "jvmTest"): "core-jvm"}[category]
            for test in ET.fromstring(z.read(name)).findall("testcase"):
                identity = test.attrib["classname"] + "." + test.attrib["name"]
                key = (category, identity)
                need(key not in cases, "duplicate native testcase")
                need(test.find("failure") is None and test.find("error") is None,
                     "failed native testcase: " + identity)
                passed = test.find("skipped") is None
                cases[key] = passed
                counters[(category, passed)] += 1
    need({k: counters[(k, True)] for k in EXPECTED} == EXPECTED, "native passing counts")
    skipped = [k for k, v in cases.items() if not v]
    need(len(skipped) == 1 and skipped[0][0] == "core-jvm", "unexpected native skip")
    need(len(required) == 23 and len(set(required)) == 23, "legacy migration requirements")
    for name in required:
        need(cases.get(("app-ios", name)) is True or cases.get(("core-ios", name)) is True,
             "required migration missing: " + name)
    new = [(key, ok) for key, ok in cases.items()
           if ".WalletPrivacyBackupTest." in key[1] or ".WalletPrivacyKabTest." in key[1]]
    need(len(new) == 20 and all(ok for _, ok in new), "privacy and backup regressions")
    need(all(sum(key[0] == target for key, _ in new) == 10 for target in ("app-ios", "app-desktop")),
         "privacy target coverage")
    for name in ("acknowledgedOutputRemainsReservedAfterHistoryRemovalAndRestart",
                 "delayedPoolUnlockRemainsBoundToTheSelectedWallet",
                 "poolOutputsPreserveDurableAddressReservations",
                 "broadcastInputStaysLockedUntilResolution"):
        need(cases.get(("app-desktop", "com.kilombino.kilowallet.app.PoolsModelTest." + name + "[desktop]"))
             is True, "round safety regression: " + name)
    return dict(passing=EXPECTED, skipped=skipped, legacyMigrationPassed=sorted(required),
                privacyBackupPassed=sorted(key for key, _ in new),
                inventorySha256=digest(json.dumps(sorted((cat, name, ok)
                    for (cat, name), ok in cases.items()), separators=(",", ":")).encode()))

def visual_results(raw, lines):
    captures, pending = [], None
    for line in lines:
        launch = re.fullmatch(r"com\.kilombino\.kilowallet: ([1-9][0-9]*)", line)
        frame = re.fullmatch(r"Wrote screenshot to: .*/screenshots/([^/]+\.png)", line)
        if launch:
            need(pending is None, "unpaired screenshot launch")
            pending = int(launch[1])
        if frame:
            need(pending is not None, "screenshot without bundle launch")
            captures.append((frame[1], pending))
            pending = None
    need(pending is None and len(captures) == 76, "76 launch/frame pairs required")
    need(len({name for name, _ in captures}) == 76, "duplicate screenshot capture")
    index = {}
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        need(members(z) == {name for name, _ in captures}, "screenshot ZIP inventory")
        for name, pid in captures:
            data = z.read(name)
            with Image.open(io.BytesIO(data)) as im:
                need(im.format == "PNG" and im.size == (1290, 2796), "screenshot format or dimensions")
                im.load()
            index[name] = dict(sha256=digest(data), dimensions=[1290, 2796], launchPID=pid)
    return index

def compiler_results(raw, lines):
    for marker in ("Xcode 26.3", "Build version 17C529", "iPhoneOS SDK 26.2 build 23C57",
                   "PASS: interrupted stage removed, published and unrelated data preserved, links not followed, and exclusive publish enforced"):
        need(lines.count(marker) == 1, "missing compiler/migration control: " + marker)
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        need(members(z) == {"xcodebuild-release.log"}, "release log member")
        data = z.read("xcodebuild-release.log")
    s = data.decode("utf-8")
    need(s.count("** BUILD SUCCEEDED **") == 1 and "** BUILD FAILED **" not in s,
         "unsigned device build failed")
    need("CODE_SIGNING_ALLOWED=NO" in s or "CODE_SIGNING_ALLOWED = NO" in s,
         "missing unsigned build setting")
    need("-target arm64-apple-ios16.0 " in s and "SDKROOT = iphoneos26.2" in s,
         "wrong device target/SDK")
    need(not re.search(r"(?m)^CodeSign ", s), "unexpected signing step")
    return dict(xcode="26.3", xcodeBuild="17C529", iphoneosSDK="26.2", sdkBuild="23C57",
                compilerTarget="arm64-apple-ios16.0", unsigned=True, releaseLogSha256=digest(data))

def verify(path, required):
    raw = Path(path).read_bytes()
    need(digest(raw) == EVIDENCE, "wrong archived native evidence")
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        members(z)
        n = json_read(z.read("strict-native-final.json"))
        need(digest(z.read("strict-native-final.json")) ==
             "57c03af5638a6e43d5f0ee74240a7faf961614e8a625dfb228fa3dec081e9a36", "strict receipt digest")
        need((n["commit"], n["tree"], n["merge"], n["run"], n["attempt"], n["job"]) ==
             (HEAD, TREE, MERGE, RUN, ATTEMPT, JOB), "strict receipt identity")
        run = json_read(z.read("run.json"))
        need((run["repository"]["full_name"], run["head_sha"], run["id"], run["run_attempt"],
              run["event"], run["conclusion"]) ==
             ("romanmodin/kilowallet-ios", HEAD, RUN, ATTEMPT, "pull_request", "success"), "run identity")
        merge, commit = (json_read(z.read(k)) for k in ("merge.json", "commit.json"))
        need((merge["sha"], merge["tree"]["sha"], [x["sha"] for x in merge["parents"]],
              commit["sha"], commit["tree"]["sha"]) == (MERGE, TREE, [BASE, HEAD], HEAD, TREE), "checkout identity")
        jobs = json_read(z.read("jobs.json"))["jobs"]
        need(len(jobs) == 1 and jobs[0]["id"] == JOB and jobs[0]["conclusion"] == "success", "job identity")
        for step in STEPS:
            need([s["conclusion"] for s in jobs[0]["steps"] if s["name"] == step] == ["success"],
                 "missing native step: " + step)
        artifacts = json_read(z.read("artifacts.json"))["artifacts"]
        need(len(artifacts) == len(ARTIFACTS), "artifact count")
        files = {}
        for name, (ident, sha) in ARTIFACTS.items():
            a = [a for a in artifacts if a["name"] == name]
            need(len(a) == 1 and a[0]["id"] == ident and a[0]["digest"] == "sha256:" + sha,
                 "artifact identity: " + name)
            files[name] = z.read(name + ".zip")
            need(digest(files[name]) == sha, "artifact bytes: " + name)
        log = z.read("job.log")
        need(digest(log) == n["logSha256"], "native job log digest")
        lines = log_lines(log)
        return dict(head=HEAD, tree=TREE, base=BASE, merge=MERGE, run=RUN, attempt=ATTEMPT, job=JOB,
                    evidenceSha256=EVIDENCE, nativeReceiptSha256=digest(z.read("strict-native-final.json")),
                    artifacts={k: dict(id=v[0], sha256=v[1]) for k, v in ARTIFACTS.items()},
                    migrations=migration_results(files["reports"], required),
                    screens=visual_results(files["screenshots"], lines),
                    compiler=compiler_results(files["release-build-log"], lines),
                    engineMarkers=n["reports"]["engine_markers"],
                    physicalInstall=False, fundedChannelRestore=False, signingApproved=False,
                    assignedReplacementBuild=None, uploaded=False)

if __name__ == "__main__":
    receipt = verify(sys.argv[1], json_read(Path(__file__).with_name("required-migrations.json").read_bytes()))
    print(json.dumps(receipt, sort_keys=True, indent=2))
