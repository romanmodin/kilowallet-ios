"""Offline PR117 check for device eligibility. Does not sign, unpack or run the product."""
import hashlib,json,plistlib,struct,sys,zipfile,runpy
from pathlib import Path
def need(x,m):
 if not x:raise ValueError(m)
def version(s):
 parts=list(map(int,s.split('.')))
 need(1<=len(parts)<=3 and 0<parts[0]<65536 and all(0<=v<256 for v in parts[1:]),'version')
 return sum(v<<shift for v,shift in zip(parts,[16,8,0]))
def commands(stream):
 header=stream.read(32);need(len(header)==32,'missing header')
 magic,cpu,_,kind,count,size,_,_=struct.unpack('<8I',header)
 need((magic,cpu,kind)==(0xfeedfacf,0x0100000c,2) and 0<count<=1024 and 8*count<=size<=1024**2,'invalid device executable')
 data=stream.read(size);need(len(data)==size,'short command table')
 at=0;found=[]
 for _ in range(count):
  need(at+8<=size,'short command')
  cmd,n=struct.unpack_from('<II',data,at);need(n>=8 and n%8==0 and at+n<=size,'invalid command')
  if cmd==0x32:
   need(n>=24,'short build command');osv,minimum,sdk,nt=struct.unpack_from('<4I',data,at+8)
   need(n==24+8*nt,'tool table');found.append((osv,minimum,sdk))
  at+=n
 need(at==size and len(found)==1,'missing or ambiguous build target')
 return found[0]
def check(path,kind,digest,build):
 root=Path(__file__).resolve().parent
 helper=root/'compare-distribution-toolchain.py'
 need(hashlib.sha256(helper.read_bytes()).hexdigest()=='1e2f1b99a70fc8b6cabc1e856d58e4f33886a4b53f202c5700f608105cdfd2c4','toolchain checker')
 # Compare the pinned Xcode and SDK metadata as well as the actual linked binary.
 runpy.run_path(str(helper))['compare'](path,kind,digest,build)
 base={'archive':'Kilowallet.xcarchive/Products/Applications/Kilowallet.app/','ipa':'Payload/Kilowallet.app/'}[kind]
 with open(path,'rb') as f:
  need(hashlib.file_digest(f,'sha256').hexdigest()==digest,'digest');f.seek(0)
  with zipfile.ZipFile(f) as z:
   plist=z.getinfo(base+'Info.plist');need(plist.file_size<4000000,'plist too large');p=plistlib.loads(z.read(plist))
   need(p.get('CFBundleExecutable')=='Kilowallet' and version(p['MinimumOSVersion'])==version('16.0'),'plist deployment target')
   entries=[i for i in z.infolist() if i.filename==base+'Kilowallet'];need(len(entries)==1,'missing or duplicate executable')
   with z.open(entries[0]) as exe:need(commands(exe)==(2,version('16.0'),version('26.2')),'linked platform, minimum OS or SDK differs')
 return dict(source='b77a270f1781f325864d2acc31f9399744b5f30e',build=build,minimumOS='16.0',sdk='26.2',sha256=digest,kind=kind)
if __name__=='__main__':print(json.dumps(check(*sys.argv[1:])))
