"""Compare a local Git source object and archived engines without checking out or executing the app."""
import hashlib
import json
import subprocess
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
pins = json.loads((HERE / "candidate.json").read_text())
sha = pins["source"]
root = Path(sys.argv[1])
assets = Path(sys.argv[2])


def git(*args):
    return subprocess.check_output(["git", "--no-replace-objects", "-C", str(root), *args])


def check(condition, label):
    if not condition:
        raise ValueError(label)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def config(data):
    pairs = [s.split("=", 1) for s in data.decode().splitlines() if "=" in s and not s.startswith(("#", "//"))]
    check(len(dict(pairs)) == len(pairs), "duplicate configuration key")
    return dict(pairs)


check(not pins["producerEnabled"] and not pins["signingAllowed"], "review only")
check(sha == pins["runs"]["81"]["source"], "wrong candidate")
check(git("rev-parse", sha + "^{tree}").decode().strip() == pins["runs"]["81"]["tree"], "source tree")
for path, wanted in pins["buildInputs"].items():
    check(digest(git("show", sha + ":" + path)) == wanted, path)
xc = config(git("show", sha + ":iosApp/Configuration/Config.xcconfig"))
check((xc["BUNDLE_ID"], xc["MARKETING_VERSION"], xc["CURRENT_PROJECT_VERSION"]) ==
      (pins["bundle"], pins["version"], pins["upstreamBuild"]), "bundle mismatch")
for name, pin in pins["engines"].items():
    raw = git("show", sha + ":" + name + "-engine/ENGINE")
    check(digest(raw) == pin["manifestSHA256"], name + " manifest")
    values = config(raw)
    check(values["commit"] == pin["commit"] and int(values["run"]) == pin["pinnedRun"]
          and values["sha256"] == pin["releaseFileSHA256"], name + " pin")
    path = assets / (name + "-workflow.zip")
    check("sha256:" + digest(path.read_bytes()) == pin["workflowZip"], name + " workflow ZIP")
    with zipfile.ZipFile(path) as z:
        inner = pin["innerPath"]
        check(z.namelist().count(inner) == 1 and digest(z.read(inner)) == values["sha256"], inner)
    check(digest((assets / "assets" / inner).read_bytes()) == values["sha256"], name + " release")
print(json.dumps(dict(source=sha, buildInputs=len(pins["buildInputs"]), engines=sorted(pins["engines"]),
                      bundle=pins["bundle"], version=pins["version"], signingAllowed=False)))
