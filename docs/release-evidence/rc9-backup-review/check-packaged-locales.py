"""Supplement the receipt, bundle-ID and archive checks with exact source-pinned resource hashes."""
import hashlib,json,sys,zipfile
from pathlib import Path
PREFIX='Kilowallet.xcarchive/Products/Applications/Kilowallet.app/compose-resources/composeResources/com.kilombino.kilowallet.app.res/files/i18n/'
def check(path):
    here=Path(__file__).parent
    pins=json.loads((here/'publisher-locales.json').read_text())
    candidate=json.loads((here/'candidate.json').read_text())
    if (pins['product'],pins['tree'])!=(candidate['publisherSourceCommit'],candidate['publisherTree']):
        raise ValueError('locale pins belong to a different product')
    expected=pins['files']
    if sorted(expected)!=['ca.json','de.json','es.json','fr.json','it.json','pt.json','zh.json']:
        raise ValueError('incomplete locale pins')
    with zipfile.ZipFile(path) as archive:
        entries=[i for i in archive.infolist() if i.filename.startswith(PREFIX) and not i.is_dir()]
        if sorted(i.filename[len(PREFIX):] for i in entries)!=sorted(expected):
            raise ValueError('archive locale set differs')
        for i in entries:
            name=i.filename[len(PREFIX):]
            if i.file_size>4_000_000 or hashlib.sha256(archive.read(i)).hexdigest()!=expected[name]:
                raise ValueError('publisher locale differs: '+name)
    return len(expected)
if __name__=='__main__':print(f'{check(sys.argv[1])} publisher locale files matched')
