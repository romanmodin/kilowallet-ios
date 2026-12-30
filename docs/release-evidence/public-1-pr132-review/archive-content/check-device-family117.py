"""Supplementary eligibility check; pass the digest and build from independent receipts."""
import hashlib,plistlib,zipfile,re,sys
def check(path,kind,digest,build):
 if not re.fullmatch('[1-9][0-9]*',build) or int(build)<=30:raise ValueError('not replacement build')
 key={'ipa':'Payload/','archive':'Kilowallet.xcarchive/Products/Applications/'}[kind]+'Kilowallet.app/Info.plist'
 with open(path,'rb') as f:
  if hashlib.file_digest(f,'sha256').hexdigest()!=digest:raise ValueError('package digest')
  f.seek(0)
  with zipfile.ZipFile(f) as z:
   entries=[i for i in z.infolist() if i.filename==key]
   if len(entries)!=1 or entries[0].file_size>4000000:raise ValueError('ambiguous or missing plist')
   p=plistlib.loads(z.read(entries[0]))
 if [p.get(k) for k in ('CFBundleIdentifier','CFBundleShortVersionString','CFBundleVersion')]!=['com.kilombino.kilowallet','1.0.0',build]:raise ValueError('bundle identity')
 family=p.get('UIDeviceFamily')
 if type(family)!=list or len(family)!=1 or type(family[0])!=int or family[0]!=1:raise ValueError('device family differs')
 if p.get('UIRequiredDeviceCapabilities')!=['arm64']:raise ValueError('changed capability declaration; review required')
 return {'family':'iPhone','required':['arm64'],'kind':kind,'sha256':digest,'build':build}
if __name__=='__main__':print(check(*sys.argv[1:]))
