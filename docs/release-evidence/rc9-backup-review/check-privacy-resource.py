"""Check resource bytes only, not the accuracy of App Store questionnaire answers."""
import hashlib,json,plistlib,sys,zipfile
from pathlib import Path
PREFIX={'archive':'Kilowallet.xcarchive/Products/Applications/Kilowallet.app/',
        'ipa':'Payload/Kilowallet.app/'}
def check(kind,path):
    here=Path(__file__).parent
    pin=json.loads((here/'privacy-resource.json').read_text())
    c=json.loads((here/'candidate.json').read_text())
    if (pin['product'],pin['tree'])!=(c['publisherSourceCommit'],c['publisherTree']):
        raise ValueError('privacy pin not for reviewed product')
    with zipfile.ZipFile(path) as z:
        entries=[i for i in z.infolist() if i.filename==PREFIX[kind]+'PrivacyInfo.xcprivacy']
        if len(entries)!=1 or entries[0].file_size>128*1024:raise ValueError('missing or ambiguous app privacy resource')
        data=z.read(entries[0])
        if hashlib.sha256(data).hexdigest()!=pin['sha256']:raise ValueError('privacy resource differs from reviewed source')
        if not isinstance(plistlib.loads(data),dict):raise ValueError('not a property list dictionary')
    return {'appManifestSha256':pin['sha256'],'resourceMatches':True}
if __name__=='__main__':print(json.dumps(check(sys.argv[1],Path(sys.argv[2])),sort_keys=True))
