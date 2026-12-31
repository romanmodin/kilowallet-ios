"""Exercise the PR91 prompt checks on disposable packages (no build allocated)."""
import hashlib, plistlib, runpy, tempfile, unittest, zipfile
from pathlib import Path
m=runpy.run_path(str(Path(__file__).with_name("check-packaged-camera.py")))
src=Path(__file__).resolve().parent/'archive-content/source'
class CameraPackage(unittest.TestCase):
 def test_camera_prompts(self):
  for kind,prefix in [('ipa','Payload/Kilowallet.app/'),('archive','Kilowallet.xcarchive/Products/Applications/Kilowallet.app/')]:
   for fault in ('none','stale base','stale French','missing French','extra locale','wrong build','wrong digest'):
    with self.subTest(kind=kind,fault=fault), tempfile.TemporaryDirectory() as d:
     package=Path(d)/'fixture.zip'; root=src/'iosApp/iosApp'
     info=plistlib.loads((root/'Info.plist').read_bytes())
     info.update(CFBundleIdentifier='com.kilombino.kilowallet',CFBundleShortVersionString='1.0.0',CFBundleVersion='32' if fault=='wrong build' else '31',DTPlatformName='iphoneos')
     if fault=='stale base':info[m['KEY']]='Scan addresses only.'
     with zipfile.ZipFile(package,'w') as z:
      z.writestr(prefix+'Info.plist',plistlib.dumps(info))
      for lang in sorted(m['LANGS']-{'en'}):
       n=lang+'.lproj/InfoPlist.strings'
       if lang=='fr' and fault=='missing French':continue
       value=m['text_value']((root/n).read_bytes())
       if lang=='fr' and fault=='stale French':value='Ancien texte.'
       z.writestr(prefix+n,plistlib.dumps({m['KEY']:value},fmt=plistlib.FMT_BINARY))
      if fault=='extra locale':z.writestr(prefix+'ja.lproj/InfoPlist.strings',b'')
     digest=hashlib.sha256(package.read_bytes()).hexdigest() if fault!='wrong digest' else '0'*64
     if fault=='none':self.assertEqual(m['check'](package,digest,kind,'31',src),sorted(m['LANGS']))
     else:
      with self.assertRaises(ValueError):m['check'](package,digest,kind,'31',src)
if __name__=='__main__':unittest.main()
