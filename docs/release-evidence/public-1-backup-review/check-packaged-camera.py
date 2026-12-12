"""Offline supplementary check: requires independently verified source, ZIP digest and build."""
import hashlib,json,plistlib,re,sys,zipfile
from pathlib import Path
LANGS={'en','ca','de','es','fr','it','pt','zh-Hans'}
KEY='NSCameraUsageDescription'
def need(test,msg):
 if not test: raise ValueError(msg)
def text_value(data):
 # Xcode may retain a localized string table as text or compile it as a plist.
 if data.startswith((b'bplist00',b'<?xml',b'<plist')):return plistlib.loads(data)[KEY]
 s=data.decode('utf-16' if data.startswith((b'\xff\xfe',b'\xfe\xff')) else 'utf-8-sig')
 s=re.sub(r'/\*.*?\*/','',s,flags=re.S)
 entries={}
 for line in filter(str.strip,s.splitlines()):
  m=re.fullmatch(r'\s*"([A-Za-z0-9]+)"\s*=\s*("(?:[^"\\]|\\.)*")\s*;\s*',line)
  need(m is not None,'unsupported text string table');need(m[1] not in entries,'duplicate string key');entries[m[1]]=json.loads(m[2])
 return entries[KEY]
def check(path,expected,kind,build,source):
 need(re.fullmatch(r'[1-9][0-9]*',build) and int(build)>30,'expected a reserved replacement build')
 receipt=json.loads(Path(__file__).with_name('candidate.json').read_bytes());need(receipt['publisherSourceCommit']=='34874e9a634c0247ad74893f7e81b1bd9a25b664','unexpected candidate')
 def src(n):
  p='iosApp/iosApp/'+n;b=(source/p).read_bytes();need(hashlib.sha256(b).hexdigest()==receipt['cameraPurposeFiles'][p],'source changed: '+n);return b
 prefix={'ipa':'Payload/Kilowallet.app/','archive':'Kilowallet.xcarchive/Products/Applications/Kilowallet.app/'}[kind]
 with path.open('rb') as f:
  need(hashlib.file_digest(f,'sha256').hexdigest()==expected,'ZIP digest mismatch');f.seek(0)
  with zipfile.ZipFile(f) as z:
   def read(n):
    e=[i for i in z.infolist() if i.filename==prefix+n];need(len(e)==1 and 0<e[0].file_size<1000000,'ambiguous or missing '+n);return z.read(e[0])
   i=plistlib.loads(read('Info.plist'));need((i['CFBundleIdentifier'],i['CFBundleShortVersionString'],i['CFBundleVersion'],i['DTPlatformName'])==('com.kilombino.kilowallet','1.0.0',build,'iphoneos'),'wrong app or build')
   need(len(i['CFBundleLocalizations'])==len(LANGS) and set(i['CFBundleLocalizations'])==LANGS and i[KEY]==plistlib.loads(src('Info.plist'))[KEY],'wrong default prompt or locales')
   names={l+'.lproj/InfoPlist.strings' for l in LANGS-{'en'}}
   actual={n[len(prefix):] for n in z.namelist() if n.startswith(prefix) and re.fullmatch(r'[^/]+\.lproj/InfoPlist\.strings',n[len(prefix):])}
   need(actual==names,'unexpected localized permission files')
   for n in names:need(text_value(read(n))==text_value(src(n)),'incorrect '+n)
 return sorted(LANGS)
if __name__=='__main__': print(json.dumps(check(Path(sys.argv[1]),*sys.argv[2:5],Path(sys.argv[5]))))
