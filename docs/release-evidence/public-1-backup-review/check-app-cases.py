"""Verify complete PR104 app suite identities, independently of the focused recovery gate."""
import hashlib, json, sys, zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

def require(ok, reason):
    if not ok:
        raise ValueError(reason)

def check(path, digest):
    raw = Path(__file__).with_name('expected-app-cases.json').read_bytes()
    require(hashlib.sha256(raw).hexdigest() == 'c8a86bb1010b412b5dbc5503d5a7f048329aa05c46afe323d8d9d595f7789e27', 'inventory changed')
    totals = {}
    with open(path, 'rb') as f:
        require(hashlib.file_digest(f, 'sha256').hexdigest() == digest, 'wrong report digest')
        with zipfile.ZipFile(f) as z:
            for platform, suites in json.loads(raw).items():
                prefix = 'app/build/test-results/' + platform + 'Test/'
                files = {prefix + 'TEST-' + name + '.xml': name for name in suites}
                members = [i for i in z.infolist() if i.filename.startswith(prefix) and i.filename.endswith('.xml')]
                require(sorted(i.filename for i in members) == sorted(files), 'suite set mismatch: ' + platform)
                totals[platform] = 0
                for info in members:
                    name = files[info.filename]
                    require(info.file_size <= 4000000, 'oversized suite')
                    root = ET.fromstring(z.read(info))
                    require(root.tag == 'testsuite' and root.get('name') == name, 'wrong suite: ' + name)
                    require(all(root.get(k) == '0' for k in ('failures','errors','skipped')), 'incomplete suite: ' + name)
                    cases = root.findall('testcase')
                    require(root.get('tests') == str(len(cases)), 'incorrect count: ' + name)
                    require(all(t.get('classname') == name and not any(t.find(k) is not None for k in ('failure','error','skipped')) for t in cases), 'invalid case: ' + name)
                    require(sorted(t.get('name','') for t in cases) == suites[name], 'case set mismatch: ' + name)
                    totals[platform] += len(cases)
    return totals

if __name__ == '__main__':
    print(json.dumps(check(*sys.argv[1:])))
