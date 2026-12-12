"""Check the job's upload receipts independently of the Actions artifact listing."""
import re,zipfile,hashlib,json
from pathlib import Path
def verify(root,run,receipt,log):
    def need(ok,msg):
        if not ok:raise ValueError(msg)
    names=['screenshots','reports','release-build-log']
    need(set(receipt)==set(names),'wrong artifact set')
    expected=[]
    for name in names:
        a=receipt[name]; i=a['id']; p=root/(name+'.zip')
        need(hashlib.sha256(p.read_bytes()).hexdigest()==a['sha256'],'zip digest')
        expected.extend(['SHA256 digest of uploaded artifact zip is '+a['sha256'],
            f'Artifact {name}.zip successfully finalized. Artifact ID {i}',
            f'Artifact {name} has been successfully uploaded! Final size is {p.stat().st_size} bytes. Artifact ID is {i}',
            f'Artifact download URL: https://github.com/romanmodin/kilowallet-ios/actions/runs/{run}/artifacts/{i}'])
    lines=[re.sub(r'^\d{4}-\d\d-\d\dT[0-9:.]+Z ','',s) for s in log.splitlines()]
    actual=[s for s in lines if s.startswith(('SHA256 digest of uploaded artifact zip is ','Artifact download URL: ')) or re.match(r'Artifact \S+ (successfully finalized\.|has been successfully uploaded!)',s)]
    need(len(actual)==len(set(actual)) and actual==[v for v in expected if v in actual],'conflicting or ambiguous upload lines')
    start=[i for i,x in enumerate(lines) if x=="##[group]Run python3 - <<'PYRECEIPT'"]
    need(len(start)==1,'missing or duplicate finalized outputs step')
    stop=next((i for i in range(start[0]+1,len(lines)) if lines[i].startswith("##[group]Post") or lines[i]=="Post job cleanup."),len(lines))
    idx=[i for i,x in enumerate(lines) if x.startswith('KW_FINAL_ARTIFACTS ')]
    need(len(idx)==1 and start[0]<idx[0]<stop,'missing, duplicate, or misplaced finalized outputs')
    expected_rows={n:{**a,'url':f"https://github.com/romanmodin/kilowallet-ios/actions/runs/{run}/artifacts/{a['id']}"} for n,a in receipt.items()}
    need(lines[idx[0]]=='KW_FINAL_ARTIFACTS '+json.dumps(expected_rows,sort_keys=True),'finalized output differs from independent artifacts')
    with zipfile.ZipFile(root/'release-build-log.zip') as z:
        need(z.namelist()==['xcodebuild-release.log'],'device log archive')
        device(z.read('xcodebuild-release.log').decode())
def device(log):
    cmd=log.splitlines()[1].split()
    if not cmd[0].endswith('/xcodebuild') or cmd[1:]!='-project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Release -sdk iphoneos -destination generic/platform=iOS -derivedDataPath build/dd CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO build'.split():
        raise ValueError('unexpected device build invocation')
    if not log.rstrip().endswith('** BUILD SUCCEEDED **') or '** BUILD FAILED **' in log or '/Release-iphoneos/Kilowallet.app' not in log:raise ValueError('device outcome')
