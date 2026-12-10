"""Reconcile an index with every original PNG in the authenticated screenshot ZIP."""
import hashlib,json,struct,sys,zipfile
from pathlib import Path
def need(ok,msg):
    if not ok:raise ValueError(msg)
def unique(pairs):
    out={}
    for k,v in pairs:
        need(k not in out,'duplicate JSON key')
        out[k]=v
    return out
def read(path):return json.loads(path.read_bytes(),object_pairs_hook=unique)
def reconcile(index,archive,expected_hash):
    with archive.open('rb') as f:
        need(hashlib.file_digest(f,'sha256').hexdigest()==expected_hash,'archive digest')
        f.seek(0)
        with zipfile.ZipFile(f) as z:
            names=z.namelist()
            need(len(index)==len(names)==76 and set(index)==set(names),'screenshot inventory')
            for member in z.infolist():
                n=member.filename
                need(n.endswith('.png') and '/' not in n and 33<=member.file_size<24000000,'unexpected screenshot entry')
                with z.open(member) as s:
                    header=s.read(24)
                    need(header[:16]==b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR','PNG header')
                    dims=list(struct.unpack('>II',header[16:24]))
                    h=hashlib.sha256(header)
                    for chunk in iter(lambda:s.read(65536),b''):h.update(chunk)
                need(dims==[1290,2796] and index[n]==[dims,h.hexdigest()],'frame differs: '+n)
    return len(names)
def review(root,archive):
    c=read(root/'candidate.json')
    need((c.get('publisherSourceCommit'),c.get('nativeRun'),c.get('nativeAttempt'),c.get('nativeJob'))==('05dd1afa8b0b77b6e95704400b519cb743eed67e',48642232546,1,149494625674),'missing current native receipt')
    p=root/'native-receipt.json'
    need(hashlib.sha256(p.read_bytes()).hexdigest()==c['nativeReceiptSha256'],'native receipt digest')
    r=read(p)
    need((r['head'],r['run'],r['attempt'],r['job'],r['artifacts'])==(c['publisherSourceCommit'],c['nativeRun'],c['nativeAttempt'],c['nativeJob'],c['nativeArtifacts']),'receipt identity')
    return reconcile(read(root/'screen-index.json'),archive,r['artifacts']['screenshots']['sha256'])
if __name__=='__main__':print(review(Path(__file__).resolve().parent,Path(sys.argv[1])))
