"""Verify the receipt emitted by the reviewed final step. Use with check-checkout.py."""
import json, re, sys, zipfile
from pathlib import Path
from hashlib import sha256

def need(ok, why):
    if not ok: raise ValueError(why)

def unique(pairs):
    need(len(dict(pairs)) == len(pairs), 'duplicate JSON key')
    return dict(pairs)

def verify(c, job, inventory, step_archive, folder):
    run, head = c['nativeRun'], c['publisherSourceCommit']
    need((job['id'], job['run_id'], job['run_attempt'], job['head_sha'], job['conclusion']) ==
         (c['nativeJob'], run, c['nativeAttempt'], head, 'success'), 'wrong job or result')
    steps = [s for s in job['steps'] if s['name'] == 'Record finalized qualification artifacts']
    need(len(steps) == 1, 'absent or ambiguous receipt step')
    step = steps[0]
    need(step['conclusion'] == 'success', 'receipt step unsuccessful')
    member = f"{job['name']}/{step['number']}_{step['name']}.txt"
    with zipfile.ZipFile(step_archive) as z:
        need(z.namelist().count(member) == 1, 'absent or ambiguous step log')
        lines = z.read(member).decode('utf-8-sig').splitlines()
    matches = [m[1] for line in lines if (m := re.fullmatch(r'\d{4}-\d\d-\d\dT[\d:.]+Z KW_FINAL_ARTIFACTS (.+)', line))]
    need(len(matches) == 1, 'missing or ambiguous receipt output')
    rows = json.loads(matches[0], object_pairs_hook=unique)
    need(set(rows) == {'reports','screenshots','release-build-log'}, 'wrong artifact set')
    need(inventory['total_count'] == len(inventory['artifacts']), 'incomplete inventory')
    ids = set()
    for name, row in rows.items():
        aid, digest = row['id'], row['sha256']
        need(type(aid) is int and aid > 0 and aid not in ids and re.fullmatch('[0-9a-f]{64}',digest), 'invalid ID or digest')
        ids.add(aid)
        need(row['url'] == f'https://github.com/romanmodin/kilowallet-ios/actions/runs/{run}/artifacts/{aid}', 'wrong URL')
        a, = [a for a in inventory['artifacts'] if a['id'] == aid]
        need((a['name'],a['expired'],a['digest'],a['workflow_run']['head_sha'],a['workflow_run']['id']) ==
             (name,False,'sha256:'+digest,head,run), 'REST record disagrees')
        f = folder/(name+'.zip')
        need(sha256(f.read_bytes()).hexdigest() == digest, 'download digest differs')
        with zipfile.ZipFile(f) as z:
            need(z.testzip() is None and len(z.namelist()) == len(set(z.namelist())), 'invalid ZIP')
    return rows

if __name__ == '__main__':
    read=lambda p:json.loads(Path(p).read_bytes(),object_pairs_hook=unique)
    print(json.dumps(verify(read(Path(__file__).with_name('candidate.json')),read(sys.argv[1]),read(sys.argv[2]),sys.argv[3],Path(sys.argv[4])),sort_keys=True))
