import json, os, pathlib, subprocess, tempfile, unittest
ROOT=pathlib.Path(__file__).resolve().parents[1]
RT="com.apple.CoreSimulator.SimRuntime.iOS-26-2"
MODEL="iPhone 16 Plus"
TYPE="com.apple.CoreSimulator.SimDeviceType.iPhone-16-Plus"
UID="11111111-2222-4333-8444-555555555555"
STUB=r"""#!/usr/bin/env python3
import os,sys,json,pathlib
a=sys.argv[1:]; mode=os.environ["TEST_MODE"]; uid=os.environ["TEST_UID"]; model=os.environ["KW_CAPTURE_MODEL"]; typ=os.environ["KW_CAPTURE_DEVICE_TYPE"]; rt=os.environ["KW_CAPTURE_RUNTIME"]
with open(os.environ["TEST_CALLS"],"a") as f: f.write(json.dumps(a)+"\n")
if a==["simctl","list","devicetypes","-j"]:
 print(json.dumps({"devicetypes":[] if mode=="missing-type" else [{"identifier":typ}]}))
elif a==["simctl","create",model,typ,rt]:
 if mode=="create-fails":sys.exit(1)
 print("invalid" if mode=="invalid-uuid" else uid)
elif a==["simctl","list","devices","available","-j"]:
 print(json.dumps({"devices":{rt:[{"name":model,"udid":uid,"deviceTypeIdentifier":"wrong" if mode=="wrong-type" else typ,"isAvailable":mode!="unavailable"},{"name":model,"udid":"older","deviceTypeIdentifier":typ,"isAvailable":True}]}}))
else:sys.exit(3)
"""
class PrepareTest(unittest.TestCase):
 def run_case(self,mode):
  with tempfile.TemporaryDirectory() as tmp:
   p=pathlib.Path(tmp);x=p/"xcrun";x.write_text(STUB);x.chmod(0o755)
   env=dict(os.environ,PATH=str(p)+":"+os.environ["PATH"],KW_CAPTURE_RUNTIME=RT,KW_CAPTURE_MODEL=MODEL,KW_CAPTURE_DEVICE_TYPE=TYPE,GITHUB_ENV=str(p/"env"),TEST_MODE=mode,TEST_UID=UID,TEST_CALLS=str(p/"calls"))
   o=subprocess.run(["bash","scripts/prepare-capture-simulator.sh"],cwd=ROOT,env=env,capture_output=True,text=True)
   calls=[json.loads(x) for x in (p/"calls").read_text().splitlines()]
   return o,(p/"env").read_text() if (p/"env").exists() else "",calls
 def test_exact_creation_and_verification(self):
  o,env,calls=self.run_case("ok");self.assertEqual(o.returncode,0,o.stderr);self.assertEqual(env,"KW_CAPTURE_UDID="+UID+"\n");self.assertEqual(calls,[["simctl","list","devicetypes","-j"],["simctl","create",MODEL,TYPE,RT],["simctl","list","devices","available","-j"]])
 def test_missing_type_no_creation(self):
  o,env,calls=self.run_case("missing-type");self.assertNotEqual(o.returncode,0);self.assertEqual(env,"");self.assertEqual(len(calls),1)
 def test_creation_failure_no_export(self):
  o,env,calls=self.run_case("create-fails");self.assertNotEqual(o.returncode,0);self.assertEqual(env,"");self.assertEqual(len(calls),2)
 def test_wrong_identity_no_fallback(self):
  for mode in ("wrong-type","invalid-uuid","unavailable"):
   with self.subTest(mode=mode):
    o,env,calls=self.run_case(mode);self.assertNotEqual(o.returncode,0);self.assertEqual(env,"");self.assertEqual(len(calls),3)
if __name__=="__main__":unittest.main()
