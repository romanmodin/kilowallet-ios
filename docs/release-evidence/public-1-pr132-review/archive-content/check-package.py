"""Confirm identity and resource bytes in an independently authenticated publisher archive or IPA."""
import hashlib,json,plistlib,re,sys,zipfile
from pathlib import Path
def check(path,kind,expected,build):
    p=json.loads(Path(__file__).with_name('candidate.json').read_bytes())
    if not re.fullmatch('[1-9][0-9]*',build) or int(build)<=int(p['unchangedSubmittedBuild']):raise ValueError('need a separately reserved replacement build')
    prefix={'ipa':'Payload/Kilowallet.app/','archive':'Kilowallet.xcarchive/Products/Applications/Kilowallet.app/'}[kind]
    with open(path,'rb') as f:
        if hashlib.file_digest(f,'sha256').hexdigest()!=expected:raise ValueError('artifact digest mismatch')
        f.seek(0)
        with zipfile.ZipFile(f) as z:
            def read(name):
                items=[i for i in z.infolist() if i.filename==prefix+name]
                if len(items)!=1 or items[0].file_size>4000000:raise ValueError('missing or ambiguous '+name)
                return z.read(items[0])
            info=plistlib.loads(read('Info.plist'))
            for k,v in dict(CFBundleIdentifier=p['bundleId'],CFBundleShortVersionString=p['version'],CFBundleVersion=build,DTPlatformName='iphoneos',CFBundleExecutable='Kilowallet',CFBundlePackageType='APPL').items():
                if info.get(k)!=v:raise ValueError('wrong '+k)
            root='compose-resources/composeResources/com.kilombino.kilowallet.app.res/files/i18n/'
            names=sorted(i.filename[len(prefix+root):] for i in z.infolist() if i.filename.startswith(prefix+root) and not i.is_dir())
            if names!=sorted(p['locales']):raise ValueError('unexpected locale set')
            for name,digest in {'PrivacyInfo.xcprivacy':p['privacy'],**{root+k:v for k,v in p['locales'].items()}}.items():
                if hashlib.sha256(read(name)).hexdigest()!=digest:raise ValueError('wrong resource '+name)
    return {'build':build,'version':p['version'],'resources':8,'digest':expected}
if __name__=='__main__':print(json.dumps(check(*sys.argv[1:]),sort_keys=True))
