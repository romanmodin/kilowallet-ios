"""Offline PR134 archive content check; never approves signing."""
import hashlib,json,runpy,sys
from pathlib import Path
R=Path(__file__).resolve().parent
PINS={'check-device-privacy134.py': '70d53265d931a2a62e2ff1e629053df6f3bee9ce75d2e7831bc1d86c815e6c13', 'check-packaged-purpose.py': '0600eedaedf029ba86b1918808870d3e06ed26e9552a5031a9b5f3da5379083c', 'local-network-purpose-review.json': '41bcb3cf1c076e25de79ddfbaaaa50f165bfd3f90ee240b35c813f8cc2f7b2f5', 'candidate.json': '840d4d51dddad88ec755f6eae24f79b4cdc0598356a64fdfbe38bd45c96c51ce'}
def h(b):return hashlib.sha256(b).hexdigest()
def need(ok,msg):
 if not ok:raise ValueError(msg)
def validate(path,sha,build):
 for n,pin in PINS.items():need(h((R/n).read_bytes())==pin,'changed reviewed input '+n)
 candidate=json.loads((R/'candidate.json').read_bytes())
 for n,pin in candidate['sourceFiles'].items():need(h((R/'source'/n).read_bytes())==pin,'source snapshot mismatch '+n)
 device=runpy.run_path(str(R/'check-device-privacy134.py'))['validate'](path,sha,build)
 purpose=runpy.run_path(str(R/'check-packaged-purpose.py'))['check'](Path(path),sha,'archive',build,R/'source')
 need(device['product']==candidate['publisherSourceCommit'] and device['productTree']==candidate['publisherTree'],'candidate mismatch')
 need(device['archiveSha256']==purpose['artifactSha256']==sha and device['build']==purpose['build']==build,'content receipt mismatch')
 return dict(result='PR134_ARCHIVE_CONTENT_MATCHES_REVIEWED_BYTES',product=device['product'],productTree=device['productTree'],archiveSha256=sha,build=build,devicePrivacy=device,purpose=purpose,nativeReceiptAuthenticated=False,producerAuthenticated=False,buildReservationVerified=False,independentApprovalVerified=False,signingApproved=False,uploaded=False,physicalInstall=False)
if __name__=='__main__':
 try:print(json.dumps(validate(*sys.argv[1:]),sort_keys=True,indent=2))
 except (ValueError,TypeError,KeyError,OSError) as e:sys.exit('HOLD: '+str(e))
