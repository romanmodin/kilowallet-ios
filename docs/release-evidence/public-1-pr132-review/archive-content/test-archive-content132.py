import hashlib,json,plistlib,runpy,struct,tempfile,unittest,zipfile
from pathlib import Path
R=Path(__file__).resolve().parent
base=runpy.run_path(str(R/'test-device-privacy132.py'))
G=runpy.run_path(str(R/'check-archive-content132.py'))
D=runpy.run_path(str(R/'check-device-privacy132.py'))
P=runpy.run_path(str(R/'check-packaged-purpose.py'))
APP=base['APP'];build='31';source=R/'source/iosApp/iosApp'
def h(p):return hashlib.sha256(p.read_bytes()).hexdigest()
class Integrated(unittest.TestCase):
 def setUp(self):
  self.temp=tempfile.TemporaryDirectory();self.addCleanup(self.temp.cleanup)
  fixture=base['Archive']();self.addCleanup(fixture.doCleanups)
  f,_=fixture.make()
  with zipfile.ZipFile(f) as z:self.entries={i.filename:z.read(i) for i in z.infolist()}
  p=plistlib.loads((source/'Info.plist').read_bytes())
  meta=plistlib.loads(self.entries[APP+'Info.plist'])
  for k in P['KEYS']|{'NSAppTransportSecurity','BGTaskSchedulerPermittedIdentifiers','UIBackgroundModes'}:meta[k]=p[k]
  meta['CFBundleLocalizations']=sorted(P['LANGS'])
  self.entries[APP+'Info.plist']=plistlib.dumps(meta)
  for l in P['LANGS']-{'en'}:
   name=l+'.lproj/InfoPlist.strings';self.entries[APP+name]=plistlib.dumps(P['strings']((source/name).read_bytes()),fmt=plistlib.FMT_BINARY)
 def pack(self):
  p=Path(self.temp.name)/'archive.zip'
  with zipfile.ZipFile(p,'w',compression=zipfile.ZIP_DEFLATED) as z:
   for n,b in self.entries.items():z.writestr(n,b)
  return p,h(p)
 def check(self):p,d=self.pack();return G['validate'](p,d,build)
 def change(self,name,key,value):
  p=APP+name;data=plistlib.loads(self.entries[p]);data[key]=value;self.entries[p]=plistlib.dumps(data)
 def test_matching(self):
  v=self.check();self.assertEqual(v['product'],'c00f0d35fc2544db4c9302dc6075e8e64968ecd8')
  for k in ('nativeReceiptAuthenticated','producerAuthenticated','buildReservationVerified','independentApprovalVerified','signingApproved','uploaded','physicalInstall'):self.assertFalse(v[k])
 def test_legacy_purpose_passes_device_but_fails_integrated(self):
  self.change('Info.plist','NSLocalNetworkUsageDescription','Local access')
  p,d=self.pack();self.assertEqual(D['validate'](p,d,build)['build'],build)
  with self.assertRaisesRegex(ValueError,'packaged value differs'):G['validate'](p,d,build)
 def test_translated_purpose_rollback(self):
  self.change('es.lproj/InfoPlist.strings','NSLocalNetworkUsageDescription','Local')
  with self.assertRaisesRegex(ValueError,'localized purpose mismatch'):self.check()
 def test_missing_translated_file(self):
  self.entries.pop(APP+'pt.lproj/InfoPlist.strings')
  with self.assertRaisesRegex(ValueError,'unexpected localized'):self.check()
 def test_added_unreviewed_privacy(self):
  self.entries[APP+'Frameworks/X.framework/PrivacyInfo.xcprivacy']=plistlib.dumps({})
  with self.assertRaisesRegex(ValueError,'additional privacy'):self.check()
 def test_wrong_family(self):
  self.change('Info.plist','UIDeviceFamily',[1,2])
  with self.assertRaisesRegex(ValueError,'device family'):self.check()
 def test_wrong_sdk(self):
  self.change('Info.plist','DTSDKName','iphoneos26.1')
  with self.assertRaisesRegex(ValueError,'DTSDKName'):self.check()
 def test_old_build(self):
  p,d=self.pack()
  with self.assertRaisesRegex(ValueError,'replacement build'):G['validate'](p,d,'30')
 def test_wrong_archive_digest(self):
  p,d=self.pack()
  with self.assertRaisesRegex(ValueError,'Archive differs'):G['validate'](p,'0'*64,build)
if __name__=='__main__':unittest.main(verbosity=2)
