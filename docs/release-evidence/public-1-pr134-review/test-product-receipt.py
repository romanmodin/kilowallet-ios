"""Synthetic mutations only; no Apple or signing access."""
import json,runpy,shutil,tempfile,unittest
from pathlib import Path
R=Path(__file__).resolve().parent
check=runpy.run_path(str(R/'check-product-receipt.py'))['check']
class Receipt(unittest.TestCase):
 def test_exact_packet(self):
  self.assertEqual(check(R),'PR134_PINNED_RECEIPTS_MATCH_NO_SIGNING_AUTHORIZATION')
 def test_tamper(self):
  cases={'candidate.json':{'publisherSourceCommit':'c00f0d35fc2544db4c9302dc6075e8e64968ecd8'},'native-receipt.json':{'attempt':2},'native-full-receipt.json':{'signingApproved':True},'engine-receipt-134.json':{'candidate':'c00f0d35fc2544db4c9302dc6075e8e64968ecd8'},'source-manifest.json':{'assignedReplacementBuild':'31'},'archive-content/candidate.json':{'publisherTree':'9f68145e7a065282f96c4adb2838b343a07acd73'}}
  with tempfile.TemporaryDirectory() as tmp:
   dst=Path(tmp)/'review';shutil.copytree(R,dst)
   for name,delta in cases.items():
    with self.subTest(name=name):
     p=dst/name;raw=p.read_bytes();d=json.loads(raw);d.update(delta);p.write_text(json.dumps(d))
     try:
      with self.assertRaises(ValueError):check(dst)
     finally:p.write_bytes(raw)
   self.assertEqual(check(dst),'PR134_PINNED_RECEIPTS_MATCH_NO_SIGNING_AUTHORIZATION')
if __name__=='__main__':unittest.main(verbosity=2)
