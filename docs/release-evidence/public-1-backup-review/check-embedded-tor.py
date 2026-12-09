"""Check the unsigned device archive, before any re-signing of its embedded framework."""
import hashlib,json,struct,sys,zipfile
from pathlib import Path
TOR_SHA="2f8839195109441fb183159f743317401c47888b118822952da67c1d3f8fef2e"
INSTALL=b"@rpath/KilombinoTor.framework/KilombinoTor"
def need(ok,why):
    if not ok: raise ValueError(why)
def linkage(data):
    need(len(data)>=32,"missing executable header")
    magic,cpu,_,kind,count,size,_,_=struct.unpack_from("<8I",data)
    need((magic,cpu,kind)==(0xfeedfacf,0x100000c,2) and 0<count<=1024 and size<=1048576 and len(data)>=32+size,"unexpected device executable")
    off=32; deps=[];paths=[]
    for _ in range(count):
        need(off+8<=32+size,"missing load command")
        cmd,n=struct.unpack_from("<II",data,off)
        need(n>=8 and n%8==0 and off+n<=32+size,"invalid load command")
        if cmd in (0xc,0x8000001c):
            minimum=24 if cmd==0xc else 12
            need(n>=minimum,"short loader command")
            start=struct.unpack_from("<I",data,off+8)[0]
            need(minimum<=start<n,"invalid loader string offset")
            string=data[off+start:off+n]
            need(b"\0" in string,"unterminated loader string")
            (deps if cmd==0xc else paths).append(string.split(b"\0",1)[0])
        off+=n
    need(off==32+size and deps.count(INSTALL)==1 and b"@executable_path/Frameworks" in paths,"missing Tor device linkage or framework search path")
def verify(z,prefix):
    def item(name):
        matches=[i for i in z.infolist() if i.filename==prefix+name]
        need(len(matches)==1,"missing or duplicate "+name)
        return matches[0]
    f=item("Frameworks/KilombinoTor.framework/KilombinoTor")
    need(0<f.file_size<=64*1024**2,"unexpected embedded Tor size")
    with z.open(f) as stream:
        digest=hashlib.file_digest(stream,"sha256").hexdigest()
    need(digest==TOR_SHA,"unsigned Tor device bytes differ from reviewed engine; inspect any packaging transformation before signing")
    with z.open(item("Kilowallet")) as stream:linkage(stream.read(32+1048576))
    return dict(unsignedTorSha256=digest,linkage=INSTALL.decode())
if __name__=="__main__":
    path,expected=sys.argv[1:]
    with Path(path).open("rb") as archive:
        need(hashlib.file_digest(archive,"sha256").hexdigest()==expected,"archive digest mismatch")
        archive.seek(0)
        with zipfile.ZipFile(archive) as z:
            print(json.dumps(verify(z,"Kilowallet.xcarchive/Products/Applications/Kilowallet.app/"),sort_keys=True))
