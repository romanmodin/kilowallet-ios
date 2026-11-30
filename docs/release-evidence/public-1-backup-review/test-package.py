import hashlib,plistlib,runpy,tempfile,unittest,zipfile
from pathlib import Path
d=Path(__file__).resolve().parent;root=d.parents[2];check=runpy.run_path(str(d/'check-package.py'))['check']
class Product(unittest.TestCase):
    def test_packaged_public_resources_and_controls(self):
        for kind,prefix in [('ipa','Payload/Kilowallet.app/'),('archive','Kilowallet.xcarchive/Products/Applications/Kilowallet.app/')]:
            for fault in ('exact','submitted','wrongDigest','substitutedSpanish','missingPrivacy','simulator'):
                with self.subTest(kind=kind,case=fault),tempfile.TemporaryDirectory() as tmp:
                    f=Path(tmp)/'test.zip';build='30' if fault=='submitted' else '999'
                    with zipfile.ZipFile(f,'w',zipfile.ZIP_DEFLATED) as z:
                        z.writestr(prefix+'Info.plist',plistlib.dumps(dict(CFBundleIdentifier='com.kilombino.kilowallet',CFBundleShortVersionString='1.0.0',CFBundleVersion=build,DTPlatformName='iphonesimulator' if fault=='simulator' else 'iphoneos',CFBundleExecutable='Kilowallet',CFBundlePackageType='APPL')))
                        if fault!='missingPrivacy':z.writestr(prefix+'PrivacyInfo.xcprivacy',(root/'iosApp/iosApp/PrivacyInfo.xcprivacy').read_bytes())
                        for p in (root/'app/src/commonMain/composeResources/files/i18n').glob('*.json'):
                            data=p.read_bytes()
                            if fault=='substitutedSpanish' and p.name=='es.json':
                                # A different translation table packaged under the same name.
                                data=b'{"Receive":"Recibir"}'
                            z.writestr(prefix+'compose-resources/composeResources/com.kilombino.kilowallet.app.res/files/i18n/'+p.name,data)
                    h=hashlib.sha256(f.read_bytes()).hexdigest()
                    if fault=='exact':self.assertEqual(check(f,kind,h,build)['resources'],8)
                    else:
                        with self.assertRaises(ValueError):check(f,kind,'0'*64 if fault=='wrongDigest' else h,build)
if __name__=='__main__':unittest.main()
