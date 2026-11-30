import json,runpy,subprocess,tempfile,unittest
from pathlib import Path
here=Path(__file__).resolve().parent
check=runpy.run_path(str(here/'check-source-inputs.py'))['check']
class SourceTest(unittest.TestCase):
    def test_product_and_modified_review_inputs(self):
        candidate=json.loads((here/'candidate.json').read_bytes())
        sha,tree=candidate['publisherSourceCommit'],candidate['publisherTree']
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp)/'source'; pins=Path(tmp)/'pins';pins.mkdir()
            subprocess.run(['git','clone','-q','--no-checkout','--local',str(here.parents[2]),str(root)],check=True)
            subprocess.run(['git','-C',str(root),'checkout','-q','--detach',sha],check=True)
            names=['candidate.json','publisher-locales.json','privacy-resource.json']
            def reset():
                for n in names:(pins/n).write_bytes((here/n).read_bytes())
            for file,keys,value in [('candidate.json',('publisherTree',),'0'*40),('candidate.json',('engines','lnd','manifestSha256'),'0'*64),('publisher-locales.json',('files','es.json'),'0'*64),('privacy-resource.json',('sha256',),'0'*64)]:
                reset()
                with self.subTest(file=file,keys=keys):
                    p=pins/file;j=json.loads(p.read_bytes());a=j
                    for k in keys[:-1]:a=a[k]
                    a[keys[-1]]=value;p.write_text(json.dumps(j))
                    with self.assertRaises(ValueError):check(root,sha,tree,pins)
            reset()
            self.assertEqual(len(check(root,sha,tree,pins)['files']),11)
            (root/'unexpected-file').touch()
            with self.assertRaisesRegex(ValueError,'clean'):check(root,sha,tree,pins)
if __name__=='__main__':unittest.main()
