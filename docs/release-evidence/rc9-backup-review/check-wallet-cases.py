"""Verify a downloaded reports ZIP against GitHub receipt and expected case names; offline."""
import hashlib,json,sys,zipfile
from collections import Counter
from pathlib import Path as P
from xml.etree import ElementTree as X
def require(ok,msg):
 if not ok: raise ValueError(msg)
def checkcases(z,expected):
 result={}
 for prefix,package,suite,suffix,names in expected:
  cls=package+'.'+suite
  path=prefix+'/TEST-'+cls+'.xml'
  require(z.namelist().count(path)==1,'absent or duplicate '+path)
  root=X.fromstring(z.read(path)); cases=root.findall('testcase')
  require(root.get('name')==cls and int(root.get('tests'))==len(cases),'suite mismatch '+suite)
  require(all(int(root.get(k))==0 for k in ('failures','skipped','errors')),'suite did not pass '+suite)
  hits=Counter(c.get('name') for c in cases if c.get('classname')==cls and all(c.find(k) is None for k in ['failure','error','skipped']))
  for name in names: require(hits[name+suffix]==1,'missing passing case '+suite+'.'+name)
  result[suite]=len(names)
 return result
def native(s):
 return [('app/build/test-results/iosX64Test','com.kilombino.kilowallet.app',c,'[iosX64]',ns) for c,ns in s['native'].items()]
vote=('build/unit-test-results/core-jvm','com.kilombino.kilowallet.core.kilojoin','AsyncRoundsE2ETest','[jvm]',['confirmationRequiresDurableVote'])
def verify(s,run,art,zpath):
 require(run['id']==s['run'] and run['head_sha']==s['source'] and run['run_attempt']==1 and run['path']=='.github/workflows/ios.yml' and run['event']=='pull_request' and run['repository']['full_name']=='romanmodin/kilowallet-ios','wrong run')
 require(any(p['number']==s['pr'] and p['head']['sha']==s['source'] for p in run['pull_requests']),'wrong PR')
 require(art['workflow_run']['id']==s['run'] and art['workflow_run']['head_sha']==s['source'] and art['name']=='reports' and not art['expired'],'wrong artifact')
 require('sha256:'+hashlib.sha256(zpath.read_bytes()).hexdigest()==art['digest'],'digest mismatch')
 with zipfile.ZipFile(zpath) as z:
  require(z.testzip() is None,'CRC failed')
  return checkcases(z,native(s)+[vote])
if __name__=='__main__':
 print(json.dumps(verify(*(json.loads(P(p).read_text()) for p in sys.argv[1:4]),P(sys.argv[4]))))
