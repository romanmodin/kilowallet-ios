"""Match an independently obtained publisher job log to its PR, checkout parents and product tree.
This checks provenance only; it cannot authorize a dispatch, signing, or upload.
"""
import json,re,sys
from pathlib import Path

OWNER="romanmodin/kilowallet-ios"
def require(ok,msg):
    if not ok:raise ValueError(msg)
def checkout(log):
    lines=[re.sub(r"^\ufeff?\d{4}-\d\d-\d\dT[0-9:.]+Z ","",s) for s in log.splitlines()]
    start=lines.index("##[group]Run actions/checkout@v4")
    stop=next(i for i in range(start+1,len(lines)) if lines[i].startswith("##[group]Run "))
    require(lines[stop]=="##[group]Run actions/setup-java@v4","unexpected next workflow step")
    commands=[i for i in range(start,stop-1) if re.fullmatch(r"\[command\]/[^ ]*/git log -1 --format=%H",lines[i])]
    require(len(commands)==1,"ambiguous checkout")
    sha=lines[commands[0]+1]; require(re.fullmatch("[0-9a-f]{40}",sha),"missing checkout SHA")
    return sha
def verify(run,job,commit,log,base,head,tree,runid,attempt,jobid):
    require(run['repository']['full_name']==OWNER and run['path']=='.github/workflows/ios.yml',"wrong repository or workflow")
    require((run['id'],run['run_attempt'],run['event'],run['conclusion'],run['head_sha'])==(runid,attempt,'pull_request','success',head),"wrong run, attempt or product")
    require(len(run['pull_requests'])==1,"missing or ambiguous PR");pr=run['pull_requests'][0]
    require(pr['base']['sha']==base and pr['head']['sha']==head and all(pr[k]['repo']['id']==run['repository']['id'] for k in ('head','base')),"wrong PR parents or fork")
    require((job['id'],job['run_id'],job['run_attempt'],job['head_sha'],job['conclusion'])==(jobid,runid,attempt,head,'success'),"job does not match")
    require(pr['number']==123 and run['head_repository']['full_name']==OWNER, "wrong PR or head repository")
    require(run['status']==job['status']=='completed', "unfinished run or job")
    steps=job['steps']
    for name in ['Test interrupted node imports on a temporary filesystem','Boot a simulator, launch the app and take screenshots',
                 'Require asynchronous round and signed reservation regressions',
                 'Unit tests (JVM and iOS simulator)','Check native tests actually ran on the Intel simulator','Verify live native engine outcomes','Build Release for iphoneos without signing','Record finalized qualification artifacts']:
        require([s['conclusion'] for s in steps if s['name']==name]==['success'],"required step missing: "+name)
    sha=checkout(log)
    require(commit['sha']==sha and [p['sha'] for p in commit['parents']]==[base,head] and commit['tree']['sha']==tree,"checkout or product tree mismatch")
    return sha
if __name__=='__main__':
    # Input JSONs: REST run, job, raw git/commits/{checkout}; log from that same job ID.
    r,j,m,log=map(Path,sys.argv[1:5])
    c=json.loads(Path(__file__).with_name('candidate.json').read_text())
    require(int(sys.argv[5])==c['nativeRun'] and int(sys.argv[6])==c['nativeAttempt'] and int(sys.argv[7])==c['nativeJob'], "wrong candidate run/attempt/job")
    require(json.loads(r.read_text())['pull_requests'][0]['number']==c['productPR'], "wrong product PR")
    print(verify(*(json.loads(p.read_text()) for p in (r,j,m)),log.read_text(encoding='utf-8-sig'),c['publisherBase'],c['publisherSourceCommit'],c['publisherTree'],*map(int,sys.argv[5:8])))
