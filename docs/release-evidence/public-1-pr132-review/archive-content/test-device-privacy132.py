"""Synthetic archive tests; actual tracked locale/privacy bytes, dummy binaries only."""
import hashlib,json,plistlib,runpy,struct,subprocess,tempfile,unittest,zipfile
from pathlib import Path
ROOT=Path(__file__).resolve().parent
G=runpy.run_path(str(ROOT/'check-device-privacy132.py'))
OLD=runpy.run_path(str(ROOT/'check-archive-handoff.py'))['check']
PKG=runpy.run_path(str(ROOT/'check-package.py'))['check']
BASE='Kilowallet.xcarchive';APP=G['APP'];BUILD='31'
REPO='/home/roman_modin/kilowallet-rc2-inspect-20261102'
def blob(path):
    return subprocess.check_output(['git','-C',REPO,'show',G['PRODUCT']+':'+path])
PRIVACY=blob('iosApp/iosApp/PrivacyInfo.xcprivacy')
LOCALES={k:blob('app/src/commonMain/composeResources/files/i18n/'+k) for k in json.loads((ROOT/'candidate.json').read_bytes())['locales']}
def ver(a,b):return (a<<16)|(b<<8)
def binary(kind,minimum=ver(16,0),sdk=ver(26,2),platform=2,uid=b'A'*16):
    commands=struct.pack('<II16s',0x1b,24,uid)+struct.pack('<6I',0x32,24,platform,minimum,sdk,0)
    return struct.pack('<8I',0xfeedfacf,0x0100000c,0,kind,2,len(commands),0,0)+commands
class Archive(unittest.TestCase):
    def make(self,plist=None,exe=None,additional=None,root_privacy=PRIVACY,build=BUILD):
        tmp=tempfile.TemporaryDirectory();self.addCleanup(tmp.cleanup)
        p=Path(tmp.name)/'synthetic.zip'
        ident=dict(CFBundleIdentifier='com.kilombino.kilowallet',CFBundleVersion=build,CFBundleShortVersionString='1.0.0')
        meta=dict(**ident,DTPlatformName='iphoneos',CFBundlePackageType='APPL',CFBundleExecutable='Kilowallet',DTPlatformVersion='26.2',DTSDKName='iphoneos26.2',DTSDKBuild='23C57',DTXcodeBuild='17C529',MinimumOSVersion='16.0',UIDeviceFamily=[1],UIRequiredDeviceCapabilities=['arm64'])
        if plist:meta.update(plist)
        with zipfile.ZipFile(p,'w',compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr(BASE+'/Info.plist',plistlib.dumps(dict(ArchiveVersion=2,ApplicationProperties=dict(**ident,ApplicationPath='Applications/Kilowallet.app'))))
            z.writestr(APP+'Info.plist',plistlib.dumps(meta))
            z.writestr(APP+'Kilowallet',binary(2) if exe is None else exe)
            z.writestr(BASE+'/dSYMs/Kilowallet.app.dSYM/Contents/Resources/DWARF/Kilowallet',binary(10))
            z.writestr(APP+'PrivacyInfo.xcprivacy',root_privacy)
            for name,b in LOCALES.items():z.writestr(APP+'compose-resources/composeResources/com.kilombino.kilowallet.app.res/files/i18n/'+name,b)
            if additional:z.writestr(APP+additional,plistlib.dumps({}))
        return p,hashlib.sha256(p.read_bytes()).hexdigest()
    def accepted_old_rejected_new(self,reason,**opts):
        p,h=self.make(**opts)
        self.assertEqual(OLD(p,h,BUILD)['CFBundleVersion'],BUILD)
        self.assertEqual(PKG(p,'archive',h,BUILD)['resources'],8)
        with self.assertRaisesRegex(ValueError,reason):G['validate'](p,h,BUILD)
    def test_matching(self):
        p,h=self.make();r=G['validate'](p,h,BUILD)
        self.assertEqual(r['result'],'UNSIGNED_ARCHIVE_DEVICE_PRIVACY_CHECKS_MATCH')
        self.assertEqual(r['privacyManifests'],{'PrivacyInfo.xcprivacy':G['PIN']})
        self.assertFalse(r['signingApproved']);self.assertFalse(r['buildReservationVerifiedByThisCheck'])
    def test_family(self):self.accepted_old_rejected_new('device family',plist={'UIDeviceFamily':[1,2]})
    def test_boolean_family(self):self.accepted_old_rejected_new('device family',plist={'UIDeviceFamily':[True]})
    def test_capability(self):self.accepted_old_rejected_new('capability',plist={'UIRequiredDeviceCapabilities':['arm64','gps']})
    def test_plist_minimum(self):self.accepted_old_rejected_new('plist deployment target',plist={'MinimumOSVersion':'18.0'})
    def test_binary_minimum(self):self.accepted_old_rejected_new('linked device target',exe=binary(2,minimum=ver(18,0)))
    def test_binary_sdk(self):self.accepted_old_rejected_new('linked device target',exe=binary(2,sdk=ver(26,1)))
    def test_sdk_declaration(self):self.accepted_old_rejected_new('DTSDKName',plist={'DTSDKName':'iphoneos26.1'})
    def test_sdk_build_declaration(self):self.accepted_old_rejected_new('DTSDKBuild',plist={'DTSDKBuild':'23C999'})
    def test_xcode_declaration(self):self.accepted_old_rejected_new('DTXcodeBuild',plist={'DTXcodeBuild':'17C999'})
    def test_platform_version(self):self.accepted_old_rejected_new('DTPlatformVersion',plist={'DTPlatformVersion':'26.1'})
    def test_nested_privacy(self):self.accepted_old_rejected_new('additional privacy manifests',additional='Frameworks/Test.framework/PrivacyInfo.xcprivacy')
    def test_root_manifest_tamper(self):
        p,h=self.make(root_privacy=plistlib.dumps({}))
        with self.assertRaisesRegex(ValueError,'wrong resource'):G['validate'](p,h,BUILD)
    def test_wrong_digest(self):
        p,h=self.make()
        with self.assertRaisesRegex(ValueError,'Archive differs'):G['validate'](p,'0'*64,BUILD)
    def test_old_build(self):
        p,h=self.make(build='30')
        with self.assertRaisesRegex(ValueError,'replacement build'):G['validate'](p,h,'30')
if __name__=='__main__':unittest.main(verbosity=2)
