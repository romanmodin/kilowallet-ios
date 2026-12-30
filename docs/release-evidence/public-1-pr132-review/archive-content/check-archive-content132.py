"""Offline PR132 archive content check; never approves signing."""
import hashlib,json,runpy,sys
from pathlib import Path
R=Path(__file__).resolve().parent
PINS={'check-device-privacy132.py': '22ba89380e70155b5cadf21f7993a6ab12283e61497be2a859f3dce7ee626f5b', 'check-packaged-purpose.py': '7e432e9bf2fd92ec994143ef9c3d821a7760cdee6f03aa6ad9e0675e15ca1512', 'local-network-purpose-review.json': '41bcb3cf1c076e25de79ddfbaaaa50f165bfd3f90ee240b35c813f8cc2f7b2f5', 'candidate.json': '13f82251dc5933a677a46716f746fe913c129776cae4ef2d287f0d15c68a994b'}
def h(b):return hashlib.sha256(b).hexdigest()
def need(ok,msg):
 if not ok:raise ValueError(msg)
def validate(path,sha,build):
 for n,pin in PINS.items():need(h((R/n).read_bytes())==pin,'changed reviewed input '+n)
 candidate=json.loads((R/'candidate.json').read_bytes())
 for n,pin in candidate['sourceFiles'].items():need(h((R/'source'/n).read_bytes())==pin,'source snapshot mismatch '+n)
 device=runpy.run_path(str(R/'check-device-privacy132.py'))['validate'](path,sha,build)
 purpose=runpy.run_path(str(R/'check-packaged-purpose.py'))['check'](Path(path),sha,'archive',build,R/'source')
 need(device['product']==candidate['publisherSourceCommit'] and device['productTree']==candidate['publisherTree'],'candidate mismatch')
 need(device['archiveSha256']==purpose['artifactSha256']==sha and device['build']==purpose['build']==build,'content receipt mismatch')
 return dict(result='PR132_ARCHIVE_CONTENT_MATCHES_REVIEWED_BYTES',product=device['product'],productTree=device['productTree'],archiveSha256=sha,build=build,devicePrivacy=device,purpose=purpose,nativeReceiptAuthenticated=False,producerAuthenticated=False,buildReservationVerified=False,independentApprovalVerified=False,signingApproved=False,uploaded=False,physicalInstall=False)
if __name__=='__main__':
 try:print(json.dumps(validate(*sys.argv[1:]),sort_keys=True,indent=2))
 except (ValueError,TypeError,KeyError,OSError) as e:sys.exit('HOLD: '+str(e))
