from pathlib import Path
import copy, hashlib, json, runpy, tempfile, unittest, zipfile
verify=runpy.run_path(str(Path(__file__).with_name("check-final-outputs.py")))["verify"]

class TestFinalReceipt(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory();self.addCleanup(tmp.cleanup);self.d=Path(tmp.name)
        self.c={"nativeRun":12,"nativeJob":22,"nativeAttempt":1,"publisherSourceCommit":"a"*40}
        self.j={"id":22,"run_id":12,"run_attempt":1,"head_sha":"a"*40,"conclusion":"success","name":"Native","steps":[{"name":"Record finalized qualification artifacts","number":23,"conclusion":"success"}]}
        self.i={"total_count":3,"artifacts":[]};self.rows={}
        for aid,n in enumerate(("reports","screenshots","release-build-log"),1):
            f=self.d/(n+".zip")
            with zipfile.ZipFile(f,"w") as z:z.writestr(n,n)
            h=hashlib.sha256(f.read_bytes()).hexdigest()
            self.rows[n]={"id":aid,"sha256":h,"url":f"https://github.com/romanmodin/kilowallet-ios/actions/runs/12/artifacts/{aid}"}
            self.i["artifacts"].append({"name":n,"id":aid,"digest":"sha256:"+h,"expired":False,"workflow_run":{"head_sha":"a"*40,"id":12}})
    def run_check(self, nlines=1, member="Native/23_Record finalized qualification artifacts.txt", raw=None):
        s="2026-12-01T19:27:00.000Z KW_FINAL_ARTIFACTS "+(json.dumps(self.rows) if raw is None else raw)+"\n"
        with zipfile.ZipFile(self.d/"attempt.zip","w") as z:z.writestr(member,s*nlines)
        return verify(self.c,self.j,self.i,self.d/"attempt.zip",self.d)
    def test_complete(self):self.assertEqual(self.run_check(),self.rows)
    def test_other_step(self):
        with self.assertRaises(ValueError):self.run_check(member='Native/17_Boot.txt')
    def test_missing(self):
        with self.assertRaises(ValueError):self.run_check(0)
    def test_duplicate(self):
        with self.assertRaises(ValueError):self.run_check(2)
    def test_duplicate_json_key(self):
        with self.assertRaises(ValueError):self.run_check(raw='{"reports":{},'+json.dumps(self.rows)[1:])
    def test_prior_attempt(self):
        self.j["run_attempt"]=2
        with self.assertRaises(ValueError):self.run_check()
    def test_changed_download(self):
        (self.d/"reports.zip").write_bytes(b"changed")
        with self.assertRaises(ValueError):self.run_check()
    def test_cross_run(self):
        self.i["artifacts"][0]["workflow_run"]["id"]=10
        with self.assertRaises(ValueError):self.run_check()
    def test_cross_url(self):
        self.rows["reports"]["url"]=self.rows["screenshots"]["url"]
        with self.assertRaises(ValueError):self.run_check()
    def test_expired(self):
        self.i["artifacts"][0]["expired"]=True
        with self.assertRaises(ValueError):self.run_check()
    def test_partial_inventory(self):
        self.i["total_count"]+=1
        with self.assertRaises(ValueError):self.run_check()
if __name__=="__main__":unittest.main()
