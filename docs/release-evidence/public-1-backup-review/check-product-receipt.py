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
 c=read('candidate.json');s=read('simulator.json');m=read('migration-108.json');p=read('package-inputs.json')
 head='c4ebf13b24ef6a26db110bc061ee99f251094413';run=49016543564;job=150767911240
 need((c['publisherSourceCommit'],c['nativeRun'],c['nativeJob'],c['nativeAttempt'],c['productPR'])==(head,run,job,1,108),'unexpected candidate')
 need(c['nativeReceiptSha256']=='dd5f4c43fc1c1167896aa029725e2a52d0d0ec8b24a69df1386fbb73f45e491a' and digest('native-receipt.json')==c['nativeReceiptSha256'],'completed native receipt absent or changed')
 n=read('native-receipt.json')
 need((n['run'],n['job'],n['head'],n['base'],n['tree'],n['attempt'],n['unsigned'])==(run,job,head,c['publisherBase'],c['publisherTree'],1,True),'wrong native result')
 need((p['head'],p['tree'],p['baseReviewedInputs'])==(head,n['tree'],n['base']),'source inputs differ')
 need((s['run'],s['attempt'],s['head'],s['tree'])==(run,1,head,n['tree']),'wrong simulator result')
 need(set(n['artifacts'])=={'reports','screenshots','release-build-log'} and all(n['artifacts'][k]==s['artifacts'][k] for k in ('reports','screenshots')),'native artifacts differ')
 need(n['artifacts']==c['nativeArtifacts'] and n['checkout']==c['nativeCheckout'],'final pins differ')
 need(set(n['namedMigrationCases'])==set(m['passed']) and digest('migration-108.json')=='e7055c1e3f4920df48ea1ac315907e09edae4b53c28e4aa80d3b8c34ec016ec5' and (m['attempt'],m['run'],m['head'],m['artifact'],m['sha256'])==(1,run,head,n['artifacts']['reports']['id'],n['artifacts']['reports']['sha256']) and len(set(m['passed']))==21,'wrong migration report')
 need(s['passing']=={'iosX64':223,'desktop':138} and s['frames']==s['checkedScreens']==76 and set(s['migrationCases'])==set(m['passed']),'incomplete simulator result')
 need(digest('engine-inputs.json')=='71722b8d7613d350d99ff171f49f1a8343165b729835664d5ac35d3366f1bd5b','wrong engine-inputs.json')
 need(digest('compiler-receipt.json')=='cbe364652cad9aa4fba83a9f5042bad4b43202807fec16e95e821dbbb311779a','wrong compiler-receipt.json')
 need(digest('simulator-launches.json')=='940bf09e986c1fd267624136c0aeddb0af57df3258b8d8a0392be3508a885189','wrong simulator-launches.json')
 need(digest('screen-index.json')==s['screenIndexSha256'],'screen index differs')
if __name__=='__main__':check(Path(__file__).resolve().parent)
