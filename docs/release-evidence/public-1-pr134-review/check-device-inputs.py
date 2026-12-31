"""Before archiving, compare the installed iPhone engine binaries to actual reviewed device bytes."""
import hashlib,json,sys
from pathlib import Path
def check(frameworks,receipt):
 r=json.loads(Path(receipt).read_bytes())
 result={}
 for name,engine in r['engineDeviceSlices'].items():
  path=Path(frameworks)/engine['path']
  if not path.is_file() or path.is_symlink():raise ValueError('missing or linked device binary: '+name)
  with path.open('rb') as f:h=hashlib.file_digest(f,'sha256').hexdigest()
  if h!=engine['deviceBinarySha256']:raise ValueError('unexpected device binary bytes: '+name)
  result[name]={'path':engine['path'],'sha256':h}
 if set(result)!={'ark','lnd','tor'}:raise ValueError('engine set')
 return result
if __name__=='__main__':
 print(json.dumps(check(sys.argv[1],Path(__file__).with_name('engine-receipt-134.json')),sort_keys=True))
