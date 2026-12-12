"""Verify candidate-specific locale checks for both distribution package layouts."""
import hashlib,io,json,plistlib,runpy,subprocess,unittest,zipfile,tempfile
from pathlib import Path
d=Path(__file__).resolve().parent; root=d.parents[2]
check=runpy.run_path(str(d/'check-package.py'))['check']
class WelcomeLocales(unittest.TestCase):
 def test_no_previous_dictionary_can_substitute(self):
  c=json.loads((d/'candidate.json').read_bytes())
  self.assertEqual(c['publisherSourceCommit'],'34874e9a634c0247ad74893f7e81b1bd9a25b664')
  self.assertEqual(c['publisherBase'],'7da414f52338140d0c1c60172f34bff037ccd214')
  loc='app/src/commonMain/composeResources/files/i18n/'
  bundle='compose-resources/composeResources/com.kilombino.kilowallet.app.res/files/i18n/'
  current={n:(root/loc/n).read_bytes() for n in c['locales']}
  previous={n:subprocess.check_output(['git','-C',str(root),'show','a365811655b8af34e3cf77911a9e30c2988dd925:'+loc+n]) for n in current}
  self.assertEqual(len(current),7)
  for n in current:self.assertNotEqual(current[n],previous[n])
  with tempfile.TemporaryDirectory() as tmp:
   path=Path(tmp)/'disposable.zip'
   for kind,prefix in [('archive','Kilowallet.xcarchive/Products/Applications/Kilowallet.app/'),('ipa','Payload/Kilowallet.app/')]:
    for stale in [None,*sorted(current)]:
     with self.subTest(kind=kind,stale=stale):
      with zipfile.ZipFile(path,'w',zipfile.ZIP_DEFLATED) as z:
       z.writestr(prefix+'Info.plist',plistlib.dumps(dict(CFBundleIdentifier=c['bundleId'],CFBundleShortVersionString=c['version'],CFBundleVersion='999',DTPlatformName='iphoneos',CFBundleExecutable='Kilowallet',CFBundlePackageType='APPL')))
       z.write(root/'iosApp/iosApp/PrivacyInfo.xcprivacy',prefix+'PrivacyInfo.xcprivacy')
       for name,data in current.items():z.writestr(prefix+bundle+name, previous[name] if stale==name else data)
      h=hashlib.sha256(path.read_bytes()).hexdigest()
      if stale is None:self.assertEqual(check(path,kind,h,'999')['resources'],8)
      else:
       with self.assertRaises(ValueError) as err:check(path,kind,h,'999')
       self.assertEqual(str(err.exception),'wrong resource '+bundle+stale)
if __name__=='__main__':unittest.main()
