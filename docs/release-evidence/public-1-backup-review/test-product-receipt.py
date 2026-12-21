"""Ensure an earlier native run or incomplete simulator result cannot pass the producer."""
from pathlib import Path
import json,runpy,shutil,tempfile,unittest
root=Path(__file__).resolve().parent
check=runpy.run_path(str(root/'check-product-receipt.py'))['check']
class ProductReceipt(unittest.TestCase):
 def test_reviewed_and_mixed_receipts(self):
  check(root)
  for filename,key,value in [('ark-continuity.json','candidate','wrong'),('native-receipt.json','newCases',[]),('native-receipt.json','syntheticUpgradePhases',17),('candidate.json','nativeRun',48979957544),('native-receipt.json','job',150650249200),('simulator.json','checkedScreens',3),('compiler-receipt.json','product','previous'),('engine-inputs.json','source','previous'),('simulator-launches.json','decodedFrames',3),('migration-123.json','passed',[])]:
   with self.subTest(file=filename), tempfile.TemporaryDirectory() as temp:
    pins=Path(temp)
    for f in root.glob('*.json'):shutil.copy2(f,pins/f.name)
    p=pins/filename;d=json.loads(p.read_bytes());d[key]=value;p.write_text(json.dumps(d))
    with self.assertRaises(ValueError):check(pins)
