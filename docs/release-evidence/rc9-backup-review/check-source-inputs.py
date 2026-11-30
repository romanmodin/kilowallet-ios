"""Check the clean publisher checkout against independent pins before fetching build inputs."""
import hashlib,json,subprocess,sys
from pathlib import Path
def check(root,src,tree,pins):
    def read(name):return json.loads((pins/name).read_bytes())
    def git(*args):return subprocess.check_output(['git','-C',str(root),*args],text=True).strip()
    c=read('candidate.json');l=read('publisher-locales.json');p=read('privacy-resource.json')
    expected=(src,tree)
    if not (expected==(c['publisherSourceCommit'],c['publisherTree'])==(l['product'],l['tree'])==(p['product'],p['tree'])==(git('rev-parse','HEAD'),git('rev-parse','HEAD^{tree}'))):raise ValueError('publisher source or pins differ')
    if git('status','--porcelain','--untracked-files=all'):raise ValueError('checkout is not clean')
    if set(c['engines'])!={'ark','lnd','tor'} or set(l['files'])!={k+'.json' for k in ('ca','de','es','fr','it','pt','zh')}:raise ValueError('incomplete inputs')
    files={k+'-engine/ENGINE':v['manifestSha256'] for k,v in c['engines'].items()}
    files.update({'app/src/commonMain/composeResources/files/i18n/'+k:v for k,v in l['files'].items()})
    files['iosApp/iosApp/PrivacyInfo.xcprivacy']=p['sha256']
    for name,digest in files.items():
        f=root/name
        if f.is_symlink() or hashlib.sha256(f.read_bytes()).hexdigest()!=digest:raise ValueError('input differs: '+name)
    return dict(source=src,tree=tree,files=files)
if __name__=='__main__':print(json.dumps(check(Path(sys.argv[1]),sys.argv[2],sys.argv[3],Path(__file__).resolve().parent),sort_keys=True))
