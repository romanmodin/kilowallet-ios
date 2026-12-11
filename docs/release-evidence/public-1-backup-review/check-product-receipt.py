"""Check a reviewed receipt's identity before starting the unsigned producer.
The separate trusted publisher job must independently authenticate the CI evidence.
"""
import hashlib,json
from pathlib import Path
def check(root):
 def read(n):return json.loads((root/n).read_bytes())
 def digest(n):return hashlib.sha256((root/n).read_bytes()).hexdigest()
 def need(ok,msg):
  if not ok:raise ValueError(msg)
 c=read('candidate.json');s=read('simulator.json');m=read('migration-98.json');p=read('package-inputs.json')
 head='7da414f52338140d0c1c60172f34bff037ccd214';run=48836954677;job=150166206118
 need((c['publisherSourceCommit'],c['nativeRun'],c['nativeJob'],c['nativeAttempt'],c['productPR'])==(head,run,job,1,98),'unexpected candidate')
 need(c['nativeReceiptSha256'] and digest('native-receipt.json')==c['nativeReceiptSha256'],'completed native receipt absent or changed')
 n=read('native-receipt.json')
 need((n['run'],n['job'],n['head'],n['base'],n['tree'],n['attempt'],n['unsigned'])==(run,job,head,c['publisherBase'],c['publisherTree'],1,True),'wrong native result')
 need((p['head'],p['tree'],p['parent'])==(head,n['tree'],n['base']),'source inputs differ')
 need((s['run'],s['attempt'],s['head'],s['tree'])==(run,1,head,n['tree']),'wrong simulator result')
 need(set(n['artifacts'])=={'reports','screenshots','release-build-log'} and all(n['artifacts'][k]==s['artifacts'][k] for k in ('reports','screenshots')),'native artifacts differ')
 need(n['artifacts']==c['nativeArtifacts'] and n['checkout']==c['nativeCheckout'],'final pins differ')
 need(n['namedMigrationReceipt']==digest('migration-98.json') and (m['attempt'],m['run'],m['head'],m['artifact'],m['sha256'])==(1,run,head,n['artifacts']['reports']['id'],n['artifacts']['reports']['sha256']) and len(set(m['passed']))==21,'wrong migration report')
 need(digest('screen-index.json')==s['screenIndexSha256'],'screen index differs')
if __name__=='__main__':check(Path(__file__).resolve().parent)
