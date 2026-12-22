"""Validate exact reviewed product pins before a credentials-isolated unsigned build. Does not authorize dispatch or signing."""
import hashlib,json
from pathlib import Path
PINS={'ark-continuity.json': '743d957115e867af51d5144ecc3477188696bb9cbad4e089e03cd53d1f57ad80', 'candidate.json': '6b5f0c008bd315fefdc80ab38f520f89de27feb32bd3f7739825786442218059', 'native-receipt.json': 'ea6ac78de49c7fae7c653786818c8dba0f8a9251671ac67a53d1914c7a509af6', 'compiler-receipt.json': '21a41e8b4fd1760b117fd55eb961ca8735c4653064d9bfca89188871f4ce5c3b', 'package-inputs.json': 'cffb1e5a0379c0f39c7f461bcd4f92549e26e195e23d0969393a2a07ef4c8af9', 'engine-inputs.json': '9836ca66478ac9fb20d9b2e40ad8dbc39ff323a000b5be2b9cac4c6a882a81e5', 'engine-device-slices.json': '14511fad3c9a2b1106babd97a79cc6fa1afdee5b4df2f7149eb733be46a75f73', 'expected-app-cases.json': '380230ae2cb50c96bc0e49240ecd0ef0537472d1410166e30b5e32edca0d9ea9', 'screen-index.json': '09247d63965787919038f79f09f1769795e414421ad614e07611bc74f74897f2', 'simulator.json': '9b20389a4285a26b9e48d26e18b2131fca81bf976c53f7cff5549eb5b9effb30', 'simulator-launches.json': 'f7cae6605052233f24c81989a50aaefe6529e2d15f22791b2cec42d2923f680e', 'migration-125.json': 'ec1f833407f5faf6350a27ebb0685a10a0bcd5b71519fa1ef243411dd9a3af3d'}
def check(root):
 def need(ok,msg):
  if not ok:raise ValueError(msg)
 def read(k):return json.loads((root/k).read_bytes())
 for k,h in PINS.items():
  need(hashlib.sha256((root/k).read_bytes()).hexdigest()==h,'changed receipt: '+k)
 c,n,p,tool,s,m,e,sl=(read(k) for k in ('candidate.json','native-receipt.json','package-inputs.json','compiler-receipt.json','simulator.json','migration-125.json','engine-inputs.json','engine-device-slices.json'))
 need((c['publisherSourceCommit'],c['publisherBase'],c['publisherTree'],c['productPR'],c['nativeRun'],c['nativeJob'],c['nativeAttempt'])==(('48e9cbd768c5924c959e72c0bdf116d3f57eef61', 'b6f723ce878048081c313932fc2d8f3e67844101', '9f8e13cfbef8de7c63d6f9d72529e5b4c28a61b9', 125, 50972791571, 157362009765, 1)),'wrong product, tree or job')
 need(c['assignedReplacementBuild'] is None and c['unchangedSubmittedBuild']=='30','unexpected build reservation')
 need((n['head'],n['base'],n['tree'],n['run'],n['job'],n['attempt'])==(c['publisherSourceCommit'],c['publisherBase'],c['publisherTree'],c['nativeRun'],c['nativeJob'],c['nativeAttempt']) and n['checkout']==c['nativeCheckout'] and n['artifacts']==c['nativeArtifacts'],'native identity')
 need(n['passing']=={'desktopTest':154,'iosX64Test':261,'jvmTest':275} and n['passed']==690 and n['skipped']==1 and n['decodedFrames']==76 and n['matchedBundleLaunches']==76 and len(n['nativeChecks'])==8 and all(n['nativeChecks'].values()) and n['syntheticUpgradePhases']==20 and n['unsigned'] is True and n['signingQualified'] is False and n['physicalInstall'] is False,'incomplete native qualification')
 ark=read('ark-continuity.json')
 need(ark['candidate']==n['head'] and ark['candidateTree']==n['tree'] and ark['qualifiedParent']==n['base'] and ark['parentNativeSHA256']=='4ba60cf96fa16a2507088ba8336067b27110afd2e5cd24963db2ff2d483a9dd5','Ark evidence')
 need(len(n['namedMigrationCases'])==23 and set(n['namedMigrationCases'])==set(m['passed']) and len(n['newCases'])==4 and n['additionalFocusedCount']==39,'migration identity')
 need(p['head']==n['head'] and p['tree']==n['tree'] and len(p['files'])==78 and p['replacementBuild'] is None and p['signed'] is False,'source pins')
 need(tool['product']==n['head'] and tool['tree']==n['tree'] and tool['nativeReceiptSha256']==PINS['native-receipt.json']==c['nativeReceiptSha256'] and tool['sourceManifestSha256']==PINS['package-inputs.json'] and tool['deviceArtifact']==n['artifacts']['release-build-log'] and tool['signingApproved'] is False,'compiler binding')
 need(set(n['artifacts'])=={'reports','screenshots','release-build-log'} and all(n['artifacts'][k]==s['artifacts'][k] for k in ('reports','screenshots')) and s['screenIndexSha256']==PINS['screen-index.json'],'artifact binding')
 need(e['source']==n['head'] and e['priorEvidenceSha256']==p['priorEngineEvidenceSha256'] and all(sl[k]['manifestSha256']==c['engineManifests'][k]==p['engineManifestHashes'][k] and sl[k]['deviceBinarySha256']==e['engines'][k]['deviceSha256'] and sl[k]['frameworkZipSha256']==e['engines'][k]['sha256'] for k in ('ark','lnd','tor')),'engine binding')
if __name__=='__main__':check(Path(__file__).resolve().parent)
