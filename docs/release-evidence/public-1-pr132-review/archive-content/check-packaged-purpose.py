"""Review-only packaged purpose-text verifier for the 1.0 candidate; no authority to sign."""
import hashlib,json,plistlib,re,sys,zipfile,xml.etree.ElementTree as ET
from pathlib import Path,PurePosixPath
HERE=Path(__file__).resolve().parent
RECEIPT_SHA='41bcb3cf1c076e25de79ddfbaaaa50f165bfd3f90ee240b35c813f8cc2f7b2f5'
KEYS={'NSLocalNetworkUsageDescription','NSCameraUsageDescription','NSFaceIDUsageDescription'}
LANGS={'en','ca','de','es','fr','it','pt','zh-Hans'}
def need(ok,msg):
 if not ok:raise ValueError(msg)
def digest(b):return hashlib.sha256(b).hexdigest()
def plist(b):
 if not b.startswith(b'bplist00'):
  root=ET.fromstring(b).find('dict');need(root is not None,'missing plist dictionary')
  keys=[x.text for x in root.findall('key')];need(len(keys)==len(set(keys)),'duplicate plist key')
 return plistlib.loads(b)
def strings(b):
 if b.startswith((b'bplist00',b'<?xml',b'<plist')):return plist(b)
 s=b.decode('utf-16' if b.startswith((b'\xff\xfe',b'\xfe\xff')) else 'utf-8-sig')
 s=re.sub(r'/\*.*?\*/','',s,flags=re.S);out={}
 for line in filter(str.strip,s.splitlines()):
  m=re.fullmatch(r'\s*"([A-Za-z0-9]+)"\s*=\s*("(?:[^"\\]|\\.)*")\s*;\s*',line)
  need(m is not None,'malformed text string table');need(m[1] not in out,'duplicate string key');out[m[1]]=json.loads(m[2])
 return out
def check(path,expected,kind,build,source):
 need(re.fullmatch('[1-9][0-9]*',build) and int(build)>30,'requires separately reserved replacement build')
 receipt=(HERE/'local-network-purpose-review.json').read_bytes()
 need(digest(receipt)==RECEIPT_SHA,'review receipt changed')
 r=json.loads(receipt)
 need(r['publisherHead']=='48ce9b9b7a2f56e6551a07cbb0832af125271e8d','wrong reviewed parent')
 def src(n):
  p='iosApp/iosApp/'+n;b=(source/p).read_bytes()
  need(digest(b)==r['files'][p]['newSha256'],'reviewed proposed source differs: '+n);return b
 prefix={'ipa':'Payload/Kilowallet.app/','archive':'Kilowallet.xcarchive/Products/Applications/Kilowallet.app/'}[kind]
 with path.open('rb') as f:
  need(hashlib.file_digest(f,'sha256').hexdigest()==expected,'ZIP digest mismatch');f.seek(0)
  with zipfile.ZipFile(f) as z:
   members=z.namelist();need(len(members)==len(set(members)),'duplicate ZIP entry')
   need(all(not n.startswith('/') and '..' not in PurePosixPath(n).parts and '\\' not in n for n in members),'unsafe ZIP member')
   def read(n):
    e=z.getinfo(prefix+n);need(0<e.file_size<1_000_000,'invalid resource size');return z.read(e)
   i=plist(read('Info.plist'));p=plist(src('Info.plist'))
   need((i['CFBundleIdentifier'],i['CFBundleShortVersionString'],i['CFBundleVersion'],i['DTPlatformName'])==('com.kilombino.kilowallet','1.0.0',build,'iphoneos'),'wrong app, version or build')
   need(len(i['CFBundleLocalizations'])==len(LANGS) and set(i['CFBundleLocalizations'])==LANGS,'unexpected locales')
   for k in KEYS|{'NSAppTransportSecurity','BGTaskSchedulerPermittedIdentifiers','UIBackgroundModes'}:need(i[k]==p[k],'packaged value differs: '+k)
   names={l+'.lproj/InfoPlist.strings' for l in LANGS-{'en'}}
   actual={n[len(prefix):] for n in members if n.startswith(prefix) and re.fullmatch(r'[^/]+\.lproj/InfoPlist\.strings',n[len(prefix):])}
   need(actual==names,'unexpected localized permission files')
   for n in sorted(names):
    before=strings(src(n));after=strings(read(n));need(set(before)==KEYS and after==before,'localized purpose mismatch: '+n)
 return {'result':'REVIEWED_PURPOSE_STRINGS_MATCH_PACKAGE','build':build,'version':'1.0.0','locales':sorted(LANGS),'artifactSha256':expected,'signingAuthorized':False,'physicalPromptTested':False}
if __name__=='__main__':
 print(json.dumps(check(Path(sys.argv[1]),*sys.argv[2:5],Path(sys.argv[5])),sort_keys=True))

