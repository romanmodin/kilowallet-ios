"""Check the clean publisher checkout against independent pins before fetching build inputs."""
import hashlib,json,subprocess,sys
from pathlib import Path
def check(root,src,tree,pins):
    def read(name):return json.loads((pins/name).read_bytes())
    def git(*args):return subprocess.check_output(['git','-C',str(root),*args],text=True).strip()
    c=read('candidate.json')
    if (src,tree)!=(c['publisherSourceCommit'],c['publisherTree']) or (src,tree)!=(git('rev-parse','HEAD'),git('rev-parse','HEAD^{tree}')):raise ValueError('publisher source or tree differs')
    if git('status','--porcelain','--untracked-files=all'):raise ValueError('checkout is not clean')
    if set(c['engineManifests'])!={'ark','lnd','tor'} or set(c['locales'])!={k+'.json' for k in ('ca','de','es','fr','it','pt','zh')}:raise ValueError('incomplete input pins')
    files={k+'-engine/ENGINE':v for k,v in c['engineManifests'].items()}
    files.update({'app/src/commonMain/composeResources/files/i18n/'+k:v for k,v in c['locales'].items()})
    files['iosApp/iosApp/PrivacyInfo.xcprivacy']=c['privacy']
    files.update(c['cameraPurposeFiles'])
    raw=(pins/'package-inputs.json').read_bytes()
    if hashlib.sha256(raw).hexdigest()!='a6b9bca4103d7665866dacba80055af98eea0cd4fd13abb344c7b6b7a713e3b8':raise ValueError('unexpected PR123 source manifest')
    receipt=json.loads(raw)
    if (receipt['head'],receipt['tree'],receipt['bundle'],receipt['version'])!=(src,tree,c['bundleId'],c['version']):raise ValueError('PR123 manifest identity differs')
    if any(receipt['files'].get(path)!=digest for path,digest in files.items()):raise ValueError('source pins disagree')
    files=receipt['files']
    for name,digest in files.items():
        f=root/name
        if f.is_symlink() or hashlib.sha256(f.read_bytes()).hexdigest()!=digest:raise ValueError('input differs: '+name)
    return dict(source=src,tree=tree,files=files)
if __name__=='__main__':print(json.dumps(check(Path(sys.argv[1]),sys.argv[2],sys.argv[3],Path(__file__).resolve().parent),sort_keys=True))
