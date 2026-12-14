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
 c=read('candidate.json');s=read('simulator.json');m=read('migration-117.json');p=read('package-inputs.json')
 head='b77a270f1781f325864d2acc31f9399744b5f30e';run=49236999125;job=151474168110
 need((c['publisherSourceCommit'],c['nativeRun'],c['nativeJob'],c['nativeAttempt'],c['productPR'])==(head,run,job,1,117),'unexpected candidate')
 need(c['nativeReceiptSha256']=='b3616b7c02d61f8fd93bf7aae125f3a47b5684f260642c2767dbc311a0038598' and digest('native-receipt.json')==c['nativeReceiptSha256'],'completed native receipt absent or changed')
 n=read('native-receipt.json')
 need((n['run'],n['job'],n['head'],n['base'],n['tree'],n['attempt'],n['unsigned'])==(run,job,head,c['publisherBase'],c['publisherTree'],1,True),'wrong native result')
 need((p['head'],p['tree'],p['baseReviewedInputs'])==(head,n['tree'],'c4ebf13b24ef6a26db110bc061ee99f251094413'),'source inputs differ')
 need((s['run'],s['attempt'],s['head'],s['tree'])==(run,1,head,n['tree']),'wrong simulator result')
 need(set(n['artifacts'])=={'reports','screenshots','release-build-log'} and all(n['artifacts'][k]==s['artifacts'][k] for k in ('reports','screenshots')),'native artifacts differ')
 need(n['artifacts']==c['nativeArtifacts'] and n['checkout']==c['nativeCheckout'],'final pins differ')
 need(set(n['namedMigrationCases'])==set(m['passed']) and digest('migration-117.json')=='7d94237e3692aebda24c3f8367d171c2758904ba69d54a1d4e010193064a01bc' and (m['attempt'],m['run'],m['head'],m['artifact'],m['sha256'])==(1,run,head,n['artifacts']['reports']['id'],n['artifacts']['reports']['sha256']) and len(set(m['passed']))==21,'wrong migration report')
 need(s['passing']=={'iosX64':247,'desktop':143,'jvm':272} and s['frames']==s['checkedScreens']==76 and set(s['migrationCases'])==set(m['passed']),'incomplete simulator result')
 need(digest('engine-inputs.json')=='c62888fb0d7739c5c2232c26af3129cae6261db6583394872d891125d41e5eb3','wrong engine-inputs.json')
 need(digest('compiler-receipt.json')=='3b2935a35c4640a9903591af37fd9622347727f64e1be64ade5e23a71dfb618c','wrong compiler-receipt.json')
 need(digest('simulator-launches.json')=='5ec2da1f54e6786cd3d4d3e496ccf7e3fc1461500e04bb5657d7dc148b31d852','wrong simulator-launches.json')
 need(digest('screen-index.json')==s['screenIndexSha256'],'screen index differs')
if __name__=='__main__':check(Path(__file__).resolve().parent)
