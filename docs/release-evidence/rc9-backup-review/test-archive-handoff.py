import hashlib,pathlib,plistlib,runpy,struct,tempfile,unittest,zipfile
mod=runpy.run_path(str(pathlib.Path(__file__).with_name("check-archive-handoff.py")))
def binary(kind, platform=2, uid=b"A"*16):
    commands = struct.pack("<II16s", 0x1b, 24, uid) + struct.pack("<6I", 0x32, 24, platform, 0, 0, 0)
    return struct.pack("<8I", 0xfeedfacf, 0x0100000c, 0, kind, 2, len(commands), 0, 0) + commands

class Handoff(unittest.TestCase):
    def make(self, archive_build="99", app_build="99", platform="iphoneos", extra=None, exe=None, symbols=binary(10)):
        t=tempfile.TemporaryDirectory(); self.addCleanup(t.cleanup)
        p=pathlib.Path(t.name)/"archive.zip"; root=mod["ROOT"]; app=mod["APP"]
        base=dict(CFBundleIdentifier="com.kilombino.kilowallet",CFBundleShortVersionString="1.0.0")
        with zipfile.ZipFile(p,"w") as z:
            z.writestr(root+"/Info.plist",plistlib.dumps(dict(ArchiveVersion=2,ApplicationProperties=dict(**base,CFBundleVersion=archive_build,ApplicationPath="Applications/Kilowallet.app"))))
            z.writestr(app+"/Info.plist",plistlib.dumps(dict(**base,CFBundleVersion=app_build,DTPlatformName=platform,CFBundlePackageType="APPL",CFBundleExecutable="Kilowallet")))
            z.writestr(app+"/Kilowallet",binary(2) if exe is None else exe)
            if symbols is not None:z.writestr(root+"/dSYMs/Kilowallet.app.dSYM/Contents/Resources/DWARF/Kilowallet", symbols)
            if extra:z.writestr(extra,b"fixture")
        return p,hashlib.sha256(p.read_bytes()).hexdigest()
    def test_matching_receipt(self):
        self.assertEqual(mod["check"](*self.make(),"99")["CFBundleVersion"],"99")
    def test_binary_and_symbol_identity(self):
        for opts in (dict(exe=b"not a binary"), dict(exe=binary(2, platform=7)),
                     dict(exe=binary(10)), dict(exe=binary(2)[:-1]), dict(symbols=None),
                     dict(symbols=binary(10, uid=b"B"*16)), dict(symbols=binary(2)),
                     dict(symbols=binary(10, platform=7))):
            with self.subTest(opts=opts), self.assertRaises(ValueError):
                mod["check"](*self.make(**opts), "99")
    def test_different_digest(self):
        p,_=self.make()
        with self.assertRaises(ValueError):mod["check"](p,"0"*64,"99")
    def test_disagreement_or_simulator(self):
        for opts in [dict(archive_build="98"),dict(app_build="98"),dict(platform="iphonesimulator"),dict(extra=mod["APP"]+"/embedded.mobileprovision")]:
            with self.subTest(opts=opts),self.assertRaises(ValueError):mod["check"](*self.make(**opts),"99")
if __name__=="__main__":unittest.main()
