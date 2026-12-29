import pathlib, plistlib, runpy, tempfile, unittest
verify = runpy.run_path(str(pathlib.Path(__file__).with_name("check-unsigned-bundle.py")))["verify"]

class BundleTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory(); self.addCleanup(tmp.cleanup)
        self.app = pathlib.Path(tmp.name); (self.app / "Kilowallet").touch()
        self.meta = dict(CFBundleVersion="999", CFBundleShortVersionString="1.0.0",
            CFBundleIdentifier="com.kilombino.kilowallet", CFBundleExecutable="Kilowallet",
            CFBundlePackageType="APPL", DTPlatformName="iphoneos")
    def check(self, **updates):
        (self.app / "Info.plist").write_bytes(plistlib.dumps({**self.meta, **updates}))
        verify(self.app, "999")
    def test_device(self): self.check()
    def test_rejects_wrong_identity(self):
        for k,v in [("CFBundleVersion","6"),("CFBundleShortVersionString","0.4.1"),("DTPlatformName","iphonesimulator"),("CFBundleIdentifier","example.other")]:
            with self.subTest(k=k), self.assertRaises(ValueError): self.check(**{k:v})
    def test_no_profile_or_signature(self):
        for entry in ["embedded.mobileprovision","_CodeSignature"]:
            p=self.app/entry; p.touch()
            with self.subTest(entry=entry), self.assertRaises(ValueError): self.check()
            p.unlink()
    def test_executable_required(self):
        (self.app / "Kilowallet").unlink()
        with self.assertRaises(ValueError): self.check()
if __name__ == "__main__": unittest.main()
