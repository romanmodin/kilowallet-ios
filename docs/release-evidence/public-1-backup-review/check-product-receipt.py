"""Validate exact reviewed product pins before a credentials-isolated unsigned build. Does not authorize dispatch or signing."""
import hashlib,json
from pathlib import Path
PINS={'ark-continuity.json': 'd15c87df1ed4d38b1cd83879a63e3b98715181810e4df5f6328688b579910f37', 'candidate.json': 'df017314ffb8c81911bf9d9c7945391bc7236d5ca87997ba9139b655112e670b', 'native-receipt.json': '4ba60cf96fa16a2507088ba8336067b27110afd2e5cd24963db2ff2d483a9dd5', 'compiler-receipt.json': 'dad7b97cee9aea5b5edc2c637bcfa16d149c7ab138da0da758cc553c383ee83d', 'package-inputs.json': 'a6b9bca4103d7665866dacba80055af98eea0cd4fd13abb344c7b6b7a713e3b8', 'engine-inputs.json': '09bdcaa8cdee1d3e4a5f6248f97840917da6777b37a149f4d26a0d4994c04d92', 'engine-device-slices.json': '14511fad3c9a2b1106babd97a79cc6fa1afdee5b4df2f7149eb733be46a75f73', 'expected-app-cases.json': '0597c331076681829672b532870fdc254dc35d872fca2e36473becda86a000cc', 'screen-index.json': '9e3baf05ecd628d224c77e3788bcff233fede06230cea84bb11c4a01e2fe67c7', 'simulator.json': 'e9f3d49c60b18af6828903b4f5b3af053a49f790a2f1f449520ea2a0a52471b9', 'simulator-launches.json': '3edb14e7d9b50cbc0ee5dbf969b964fa47c033c1310603de56026783d0916030', 'migration-123.json': '0a70ddded03a12bf50e47dd4bbec8c80d321853b78648b04fda5fdcaa84e532a'}
def check(root):
 def need(ok,msg):
  if not ok:raise ValueError(msg)
 def read(k):return json.loads((root/k).read_bytes())
 for k,h in PINS.items():
  need(hashlib.sha256((root/k).read_bytes()).hexdigest()==h,'changed receipt: '+k)
 c,n,p,tool,s,m,e,sl=(read(k) for k in ('candidate.json','native-receipt.json','package-inputs.json','compiler-receipt.json','simulator.json','migration-123.json','engine-inputs.json','engine-device-slices.json'))
 need((c['publisherSourceCommit'],c['publisherBase'],c['publisherTree'],c['productPR'],c['nativeRun'],c['nativeJob'],c['nativeAttempt'])==(('b6f723ce878048081c313932fc2d8f3e67844101', 'bd64eb17cdd0a1bdce8b5e68fc03b52659917d99', '7ef84fccb04f4f6d62da1e7dfd28432b4705d4a7', 123, 50823641903, 156852409904, 1)),'wrong product, tree or job')
 need(c['assignedReplacementBuild'] is None and c['unchangedSubmittedBuild']=='30','unexpected build reservation')
 need((n['head'],n['base'],n['tree'],n['run'],n['job'],n['attempt'])==(c['publisherSourceCommit'],c['publisherBase'],c['publisherTree'],c['nativeRun'],c['nativeJob'],c['nativeAttempt']) and n['checkout']==c['nativeCheckout'] and n['artifacts']==c['nativeArtifacts'],'native identity')
 need(n['passing']=={'desktopTest':152,'iosX64Test':259,'jvmTest':275} and n['passed']==686 and n['skipped']==1 and n['decodedFrames']==76 and n['matchedBundleLaunches']==76 and len(n['nativeChecks'])==8 and all(n['nativeChecks'].values()) and n['syntheticUpgradePhases']==18 and n['unsigned'] is True and n['signingQualified'] is False and n['physicalInstall'] is False,'incomplete native qualification')
 ark=read('ark-continuity.json')
 need(ark['candidate']==n['head'] and ark['candidateTree']==n['tree'] and ark['qualifiedParent']==n['base'] and ark['parentNativeSHA256']=='522106d7db9973e44e539e1ad8fc4188aa6ec415cc66f19e7c14b033c1556734','Ark evidence')
 need(len(n['namedMigrationCases'])==21 and set(n['namedMigrationCases'])==set(m['passed']) and len(n['newCases'])==4 and n['additionalFocusedCount']==37,'migration identity')
 need(p['head']==n['head'] and p['tree']==n['tree'] and len(p['files'])==78 and p['replacementBuild'] is None and p['signed'] is False,'source pins')
 need(tool['product']==n['head'] and tool['tree']==n['tree'] and tool['nativeReceiptSha256']==PINS['native-receipt.json']==c['nativeReceiptSha256'] and tool['sourceManifestSha256']==PINS['package-inputs.json'] and tool['deviceArtifact']==n['artifacts']['release-build-log'] and tool['signingApproved'] is False,'compiler binding')
 need(set(n['artifacts'])=={'reports','screenshots','release-build-log'} and all(n['artifacts'][k]==s['artifacts'][k] for k in ('reports','screenshots')) and s['screenIndexSha256']==PINS['screen-index.json'],'artifact binding')
 need(e['source']==n['head'] and e['priorEvidenceSha256']==p['priorEngineEvidenceSha256'] and all(sl[k]['manifestSha256']==c['engineManifests'][k]==p['engineManifestHashes'][k] and sl[k]['deviceBinarySha256']==e['engines'][k]['deviceSha256'] and sl[k]['frameworkZipSha256']==e['engines'][k]['sha256'] for k in ('ark','lnd','tor')),'engine binding')
if __name__=='__main__':check(Path(__file__).resolve().parent)
