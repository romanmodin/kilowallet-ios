"""Validate exact reviewed product pins before a credentials-isolated unsigned build. Does not authorize dispatch or signing."""
import hashlib,json
from pathlib import Path
PINS={'candidate.json': '57d2eee544e0c8a78acd78f2ffed8a889eb1e84361dfec6e6313b5f57e6a3860', 'native-receipt.json': '522106d7db9973e44e539e1ad8fc4188aa6ec415cc66f19e7c14b033c1556734', 'compiler-receipt.json': 'ee89a88e9fba7463f2e6101e30d3503fe855002f51c24c31b585160666ef2087', 'package-inputs.json': '3943c97f5dcc43b5cef019f28246284333250f5a65ae39a3e56398e74814b0a9', 'engine-inputs.json': 'da3e88af1ed3cd217a737061fcfdece70e21299722183095ff4a6e7892ebc1b1', 'engine-device-slices.json': '14511fad3c9a2b1106babd97a79cc6fa1afdee5b4df2f7149eb733be46a75f73', 'expected-app-cases.json': 'd33d8eca1f18df7aba749bc4d7311d3e6eb84a0e92034d80d7bbbfd75f8b61ad', 'screen-index.json': 'dae91d7bd9695c0c57e828152b4df56b9846e961330ca547505859381e65fe10', 'simulator.json': '20d89ec60a6d1843410151d8542ce1344ced2f893f70249e65aa3ca21dd96d0d', 'simulator-launches.json': '0be4c9d6fee59dfac4960785b856bf884ca6e709e8d2a7ddd43bc326e3e5878e', 'migration-121.json': '71ba31f3b39af61b3fbd32ed34031ba6a149f4f26c260abf886e6bd2a7428af7'}
def check(root):
 def need(ok,msg):
  if not ok:raise ValueError(msg)
 def read(k):return json.loads((root/k).read_bytes())
 for k,h in PINS.items():
  need(hashlib.sha256((root/k).read_bytes()).hexdigest()==h,'changed receipt: '+k)
 c,n,p,tool,s,m,e,sl=(read(k) for k in ('candidate.json','native-receipt.json','package-inputs.json','compiler-receipt.json','simulator.json','migration-121.json','engine-inputs.json','engine-device-slices.json'))
 need((c['publisherSourceCommit'],c['publisherBase'],c['publisherTree'],c['productPR'],c['nativeRun'],c['nativeJob'],c['nativeAttempt'])==(('bd64eb17cdd0a1bdce8b5e68fc03b52659917d99', '600fa1f98ca6ea7f8fa40fa4b6dd2264d96ea49c', '549ba85a81a459f219dfc31e98d85093aabc07b8', 121, 50011911622, 154230970679, 2)),'wrong product, tree or job')
 need(c['assignedReplacementBuild'] is None and c['unchangedSubmittedBuild']=='30','unexpected build reservation')
 need((n['head'],n['base'],n['tree'],n['run'],n['job'],n['attempt'])==(c['publisherSourceCommit'],c['publisherBase'],c['publisherTree'],c['nativeRun'],c['nativeJob'],c['nativeAttempt']) and n['checkout']==c['nativeCheckout'] and n['artifacts']==c['nativeArtifacts'],'native identity')
 need(n['passing']=={'desktopTest':150,'iosX64Test':257,'jvmTest':275} and n['passed']==682 and n['skipped']==1 and n['decodedFrames']==76 and n['matchedBundleLaunches']==76 and len(n['nativeChecks'])==8 and all(n['nativeChecks'].values()) and n['arkNativeParserQualified'] is True and n['unsigned'] is True and n['signingQualified'] is False and n['physicalInstall'] is False,'incomplete native qualification')
 need(len(n['namedMigrationCases'])==21 and set(n['namedMigrationCases'])==set(m['passed']) and len(n['newCases'])==8 and n['additionalFocusedCount']==19,'migration identity')
 need(p['head']==n['head'] and p['tree']==n['tree'] and len(p['files'])==77 and p['replacementBuild'] is None and p['signed'] is False,'source pins')
 need(tool['product']==n['head'] and tool['tree']==n['tree'] and tool['nativeReceiptSha256']==PINS['native-receipt.json']==c['nativeReceiptSha256'] and tool['sourceManifestSha256']==PINS['package-inputs.json'] and tool['deviceArtifact']==n['artifacts']['release-build-log'] and tool['signingApproved'] is False,'compiler binding')
 need(set(n['artifacts'])=={'reports','screenshots','release-build-log'} and all(n['artifacts'][k]==s['artifacts'][k] for k in ('reports','screenshots')) and s['screenIndexSha256']==PINS['screen-index.json'],'artifact binding')
 need(e['source']==n['head'] and e['priorEvidenceSha256']==p['priorEngineEvidenceSha256'] and all(sl[k]['manifestSha256']==c['engineManifests'][k]==p['engineManifestHashes'][k] and sl[k]['deviceBinarySha256']==e['engines'][k]['deviceSha256'] and sl[k]['frameworkZipSha256']==e['engines'][k]['sha256'] for k in ('ark','lnd','tor')),'engine binding')
if __name__=='__main__':check(Path(__file__).resolve().parent)
