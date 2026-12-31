"""Review-only supplementary pre-sign gate for the exact PR134 candidate.
No credentials or Apple/GitHub mutations. The archive hash/build must be
independently authenticated and separately reserved by the protected process.
"""
import hashlib,json,plistlib,re,runpy,sys,zipfile
from pathlib import Path
PRODUCT='9e604ebc7a9daea0aa6ffd10b3c7749f9f24292a'
TREE='a7ec5c1ef6204808b29fefb8e86b7366bcad92f5'
PRODUCER=None
PRODUCER_TREE=None
PIN='1f2b61b73d00d81cbc942ba97f465058e5c76697e1dbcc17df6e2d3b0fabb4c4'
APP='Kilowallet.xcarchive/Products/Applications/Kilowallet.app/'
FILES={
 'check-archive-handoff.py':'d479c87a03ae3646221c72c068e5e847a508d274d79e2c8e41db17e57a57e7e0',
 'check-package.py':'fec0c10cb161fa9b99da3e9c97f8b4342f19cb349fcc615f72b93c3584f11b95',
 'candidate.json':'840d4d51dddad88ec755f6eae24f79b4cdc0598356a64fdfbe38bd45c96c51ce',
 'check-device-family117.py':'3cd9e0d901b41a3f3218aa744a3a50570aeba308aeca6581d96f5aeff97ae7b3',
 'verify-minimum-ios117.py':'6524b11150264800445680ace5ad171461ac0a74cc5a84c6d24fa8976fbab616',
}
def require(ok,reason):
    if not ok: raise ValueError(reason)
def digest(p):
    with Path(p).open('rb') as f: return hashlib.file_digest(f,'sha256').hexdigest()
def validate(path,archive_pin,build):
    require(isinstance(build,str) and re.fullmatch(r'[1-9][0-9]*',build) and int(build)>30,'separately reserved replacement build required')
    require(isinstance(archive_pin,str) and re.fullmatch(r'[0-9a-f]{64}',archive_pin),'expected archive SHA256')
    root=Path(__file__).resolve().parent
    for name,pin in FILES.items():
        require(digest(root/name)==pin,'reviewed helper pin mismatch: '+name)
    # Delegate the existing bounded ZIP, path, CRC, bundle, UUID, and
    # source resource validation to the exact reviewed reviewed checker bytes.
    identity=runpy.run_path(str(root/'check-archive-handoff.py'))['check'](path,archive_pin,build)
    resources=runpy.run_path(str(root/'check-package.py'))['check'](path,'archive',archive_pin,build)
    family=runpy.run_path(str(root/'check-device-family117.py'))['check'](path,'archive',archive_pin,build)
    version=runpy.run_path(str(root/'verify-minimum-ios117.py'))
    with Path(path).open('rb') as f:
        require(hashlib.file_digest(f,'sha256').hexdigest()==archive_pin,'archive digest mismatch')
        f.seek(0)
        with zipfile.ZipFile(f) as z:
            def item(name,limit):
                entries=[i for i in z.infolist() if i.filename==APP+name]
                require(len(entries)==1 and not entries[0].is_dir() and 0<entries[0].file_size<=limit,'missing/oversized/ambiguous member: '+name)
                return entries[0]
            meta=plistlib.loads(z.read(item('Info.plist',1024**2)))
            expected={'DTXcodeBuild':'17C529','DTSDKName':'iphoneos26.2','DTSDKBuild':'23C57','DTPlatformName':'iphoneos','DTPlatformVersion':'26.2'}
            for key,value in expected.items():require(meta.get(key)==value,'wrong archive '+key)
            require(isinstance(meta.get('MinimumOSVersion'),str) and version['version'](meta['MinimumOSVersion'])==version['version']('16.0'),'wrong plist deployment target')
            with z.open(item('Kilowallet',2*1024**3)) as exe:
                require(version['commands'](exe)==(2,version['version']('16.0'),version['version']('26.2')),'wrong linked device target/minimum OS/SDK')
            # Every packaged manifest must be accounted for before signing,
            # including framework or nested resource bundle manifests.
            manifests={}
            for i in z.infolist():
                if not i.filename.startswith(APP) or not i.filename.casefold().endswith('.xcprivacy'):continue
                require(not i.is_dir() and 0<i.file_size<=1024**2,'invalid privacy manifest entry')
                raw=z.read(i)
                require(isinstance(plistlib.loads(raw),dict),'invalid privacy manifest format')
                manifests[i.filename[len(APP):]]=hashlib.sha256(raw).hexdigest()
            require(manifests.get('PrivacyInfo.xcprivacy')==PIN,'wrong app privacy manifest')
            require(set(manifests)=={'PrivacyInfo.xcprivacy'},'additional privacy manifests require independent review: '+', '.join(sorted(set(manifests)-{'PrivacyInfo.xcprivacy'})))
    return {'result':'UNSIGNED_ARCHIVE_DEVICE_PRIVACY_CHECKS_MATCH','product':PRODUCT,'productTree':TREE,'expectedProducer':PRODUCER,'expectedProducerTree':PRODUCER_TREE,'archiveSha256':archive_pin,'build':build,'bundle':identity['CFBundleIdentifier'],'version':identity['CFBundleShortVersionString'],'executableUUID':identity['executableUUID'],'deviceFamily':family['family'],'minimumOS':'16.0','sdk':'26.2','xcodeBuild':'17C529','sdkBuild':'23C57','resourceCount':resources['resources'],'privacyManifests':manifests,'producerRunAuthenticatedByThisCheck':False,'buildReservationVerifiedByThisCheck':False,'signingApproved':False,'uploaded':False,'legalAttestationsVerified':False}
if __name__=='__main__':print(json.dumps(validate(*sys.argv[1:]),sort_keys=True,indent=2))
