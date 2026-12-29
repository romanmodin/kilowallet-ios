"""Review-only, no signing credentials or release dispatch."""
import hashlib,json,os,stat,subprocess,sys
from pathlib import Path
def require(ok,reason):
 if not ok:raise ValueError(reason)
def check(root,packet,manifest_sha):
 root=Path(root); packet=Path(packet)
 raw=(packet/'source-manifest.json').read_bytes()
 require(hashlib.sha256(raw).hexdigest()==manifest_sha,'manifest digest')
 m=json.loads(raw); c=(packet/'candidate.json').read_bytes()
 require(hashlib.sha256(c).hexdigest()==m['candidateSha256'],'candidate digest')
 require(hashlib.sha256((packet/'native-receipt.json').read_bytes()).hexdigest()==m['nativeReceiptSha256'],'native receipt digest')
 c=json.loads(c); n=json.loads((packet/'native-receipt.json').read_bytes())
 require((m['head'],m['tree'],m['productPR'])==(c['publisherSourceCommit'],c['publisherTree'],c['productPR']) and (m['head'],m['tree'])==(n['commit'],n['tree']),'candidate identity')
 require(m['assignedReplacementBuild'] is None and c['assignedReplacementBuild'] is None and not m['signed'] and not m['uploaded'] and not m['independentReview'],'review only')
 def git(*args):return subprocess.check_output(['git','-C',str(root),*args])
 require(git('rev-parse','HEAD').decode().strip()==m['head'] and git('rev-parse','HEAD^{tree}').decode().strip()==m['tree'],'wrong checkout')
 require(not git('status','--porcelain','-z','--untracked-files=all'),'dirty checkout')
 actual={}
 for entry in git('ls-tree','-r','-l','-z','HEAD').split(b'\0'):
  if entry:
   header,path=entry.split(b'\t',1); mode,typ,oid,size=header.decode().split()
   require(typ=='blob','not regular blob')
   actual[path.decode()]=(mode,oid,int(size))
 require(set(actual)==set(m['files']),'file set differs')
 for name,pin in m['files'].items():
  require(actual[name]==(pin['mode'],pin['gitBlob'],pin['bytes']),'tree entry differs: '+name)
  f=root/name
  require(not f.is_symlink() and f.is_file(),'not regular file: '+name)
  b=f.read_bytes()
  require(len(b)==pin['bytes'] and hashlib.sha256(b).hexdigest()==pin['sha256'],'file bytes differ: '+name)
  require(bool(f.stat().st_mode & stat.S_IXUSR)==(pin['mode']=='100755'),'executable mode differs: '+name)
 return len(actual)
if __name__=='__main__': print(check(*sys.argv[1:]))
