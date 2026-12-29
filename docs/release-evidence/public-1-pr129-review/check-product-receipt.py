"""Check the exact native/source/device receipts. This is not release authorization."""
import hashlib,json
from pathlib import Path
PINS = {'candidate.json': '2604b64943218be18284d40749e9c438886e541ff5cf76e2be835e7d1f22aba1', 'source-manifest.json': 'f0b8bef90925675f750591b6e7a7e4473476145a419b1b99a58f4d29f0fb81f7', 'native-receipt.json': '57c03af5638a6e43d5f0ee74240a7faf961614e8a625dfb228fa3dec081e9a36', 'native-review-receipt.json': '85fc89c1899c95e053c0f4817b2890cf64d905f234dbb2e8f92ca66f09d7ea51', 'engine-receipt-129.json': 'c8b4398c67ed49ca4b4b93a774649ba6caf606c6466b0b5d978923ec1d5325ea', 'engine-device-slices.json': '14511fad3c9a2b1106babd97a79cc6fa1afdee5b4df2f7149eb733be46a75f73', 'required-migrations.json': 'c53f5695018552685d0402d3f5c7687e891a0101e6fd49d40dce70713c1e5ac5', 'verify-source.py': '3804986cfa8dcd78358668af91c0ebe3743f962679e8513141495e07c442028f', 'check-package.py': 'fec0c10cb161fa9b99da3e9c97f8b4342f19cb349fcc615f72b93c3584f11b95', 'check-packaged-camera.py': 'e0a2acf0922673d1b2476443ea66d45368e66249dbd28ab484d8f65b6bf6c995', 'check-archive-handoff.py': 'd479c87a03ae3646221c72c068e5e847a508d274d79e2c8e41db17e57a57e7e0', 'check-embedded-tor.py': '23ce55a0e150f9e01e4f015b06522b70ba329c6725e0304f7052d7891a0d02e8', 'check-unsigned-bundle.py': '41f7b05f4570d51dbc210939b3b477562c8876dc83ac3c01d3be1a6449755c28', 'check-device-inputs.py': 'e19f4e8640639ce014dd461595019c30a292f094d861930afd320ca6fb068151', 'produce-unsigned.sh': 'eac0fbddff5354a6b18230c1d387f403f8f06e6a89f4ec77180b39c0de8061c4'}
def need(ok,why):
 if not ok:raise ValueError(why)
def check(root):
 def j(k):return json.loads((root/k).read_bytes())
 for k,h in PINS.items():
  need(hashlib.sha256((root/k).read_bytes()).hexdigest()==h,'changed pinned file: '+k)
 c,m,n,r,e,sl=(j(k) for k in ('candidate.json','source-manifest.json','native-receipt.json','native-review-receipt.json','engine-receipt-129.json','engine-device-slices.json'))
 head='8214a0bb507942ea9c50ba45f15e9eef5eb0f150'; tree='9442ef35ae4026d309830b805c3f62c1f0097ce4'; base='57f5af8e9c589c069d5ad27c4f271baaa70bdb4f'
 need((c['publisherSourceCommit'],c['publisherTree'],c['publisherBase'],c['productPR'])==(head,tree,base,129),'wrong product')
 need((r['head'],m['head'],n['commit'],e['candidate'])==(head,)*4 and (r['tree'],m['tree'],n['tree'],e['tree'])==(tree,)*4 and r['base']==base,'source/receipt mismatch')
 need((c['nativeRun'],c['nativeAttempt'],c['nativeJob'])==(r['run'],r['attempt'],r['job'])==(e['nativeRun'],e['nativeAttempt'],e['nativeJob'])==(52442697123,1,162229429469),'native identity')
 need(c['nativeReceiptSha256']==r['nativeReceiptSha256']==m['nativeReceiptSha256']==PINS['native-receipt.json'],'native receipt pin')
 need(e['sourceManifestSha256']==PINS['source-manifest.json'] and m['candidateSha256']==PINS['candidate.json'] and len(m['files'])==405,'source manifest')
 need(c['nativeArtifacts']==r['artifacts'] and r['artifacts']=={k:{x:n['artifacts'][k][x] for x in ('id','sha256')} for k in n['artifacts']},'artifact identity')
 need(r['migrations']['passing']=={'app-desktop':169,'app-ios':141,'core-ios':134,'core-jvm':278} and len(r['migrations']['skipped'])==1 and len(r['migrations']['legacyMigrationPassed'])==23 and len(r['migrations']['privacyBackupPassed'])==20,'migration evidence')
 need(set(r['migrations']['legacyMigrationPassed'])==set(j('required-migrations.json')) and len(r['screens'])==76 and n['screenshots']==76,'native visual/migration evidence')
 need(len(r['engineMarkers'])==8 and all(r['engineMarkers'].values()),'native engine outcomes')
 need(r['compiler']['compilerTarget']=='arm64-apple-ios16.0' and r['compiler']['xcode']=='26.3' and r['compiler']['xcodeBuild']=='17C529' and r['compiler']['iphoneosSDK']=='26.2' and r['compiler']['sdkBuild']=='23C57' and r['compiler']['unsigned'] is True,'toolchain')
 need(set(e['engineDeviceSlices'])=={'ark','lnd','tor'} and len(e['arkNamedInputsUnchangedFromPR125'])==24,'engine scope')
 for k in ('ark','lnd','tor'):
  x=e['engineDeviceSlices'][k]
  need(x=={a:sl[k][a] for a in ('path','deviceBinarySha256','loadCommands','unclassifiedMembers')} and not x['unclassifiedMembers'],'engine slices')
  need(e['frameworkZipSha256'][k]==sl[k]['frameworkZipSha256'] and e['frameworkZipSha256'][k] in n['engineHashes'].values() and sl[k]['manifestSha256']==c['engineManifests'][k]==m['files'][k+'-engine/ENGINE']['sha256'],'engine pins')
 need(e['lndArtifactID']==13926151586 and e['lndOuterSha256']==sl['lnd']['outerSha256'].removeprefix('sha256:'),'LND artifact')
 need(c['assignedReplacementBuild'] is None and r['assignedReplacementBuild'] is None and m['assignedReplacementBuild'] is None and not r['signingApproved'] and not r['uploaded'] and not r['physicalInstall'] and not r['fundedChannelRestore'] and not e['signed'] and not m['independentReview'],'review only')
 return 'PR129_PINNED_RECEIPTS_MATCH_NO_SIGNING_AUTHORIZATION'
if __name__=='__main__':print(check(Path(__file__).resolve().parent))
