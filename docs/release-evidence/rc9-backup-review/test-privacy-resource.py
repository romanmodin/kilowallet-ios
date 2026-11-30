import hashlib,json,pathlib,plistlib,runpy,subprocess,tempfile,unittest,zipfile
d=pathlib.Path(__file__).resolve().parent
mod=runpy.run_path(str(d/'check-privacy-resource.py'))
class Resource(unittest.TestCase):
    def test_resource_is_at_exact_path_and_matches_source(self):
        product=json.loads((d/'candidate.json').read_text())['publisherSourceCommit']
        source=subprocess.check_output(['git','-C',str(d),'show',product+':iosApp/iosApp/PrivacyInfo.xcprivacy'])
        modified=plistlib.loads(source);modified['NSPrivacyTracking']=True
        for kind,prefix in mod['PREFIX'].items():
            for case,data,path in [('exact',source,'PrivacyInfo.xcprivacy'),('changed',plistlib.dumps(modified),'PrivacyInfo.xcprivacy'),('nested',source,'other/PrivacyInfo.xcprivacy')]:
                with self.subTest(kind=kind,case=case),tempfile.TemporaryDirectory() as t:
                    archive=pathlib.Path(t)/'sample.zip'
                    with zipfile.ZipFile(archive,'w') as z:z.writestr(prefix+path,data)
                    if case=='exact':self.assertEqual(mod['check'](kind,archive)['appManifestSha256'],hashlib.sha256(source).hexdigest())
                    else:
                        with self.assertRaises(ValueError):mod['check'](kind,archive)
if __name__=='__main__':unittest.main()
