import hashlib,json,runpy,tempfile,zipfile,warnings
from pathlib import Path
from xml.etree import ElementTree as E

here=Path(__file__).resolve().parent
check=runpy.run_path(str(here/'check-app-cases.py'))['check']
expected=json.loads((here/'expected-app-cases.json').read_bytes())
with tempfile.TemporaryDirectory() as tmp:
    path=Path(tmp)/'synthetic.zip'
    for mode in ('good','wrong hash','missing suite','extra suite','duplicate suite','skip','error','failure','wrong platform','wrong class','wrong count','duplicate case','renamed'):
        with zipfile.ZipFile(path,'w') as z:
            for platform,suites in expected.items():
                for name,names in suites.items():
                    member=f'app/build/test-results/{platform}Test/TEST-{name}.xml'
                    root=E.Element('testsuite',name=name,tests=str(len(names)),failures='0',errors='0',skipped='0')
                    for n in names:
                        E.SubElement(root,'testcase',classname=name,name=n)
                    if platform=='iosX64' and name.endswith('.WalletModelTest'):
                        if mode=='missing suite': continue
                        if mode=='extra suite': z.writestr(member+'.xml',E.tostring(root))
                        if mode=='duplicate suite': z.writestr(member,E.tostring(root))
                        if mode=='skip': E.SubElement(root[0],'skipped')
                        if mode in ('failure','error'): E.SubElement(root[0],mode)
                        if mode=='wrong platform': root[0].set('name',names[0].replace('iosX64','desktop'))
                        if mode=='wrong class': root[0].set('classname','Other')
                        if mode=='wrong count': root.set('tests',str(len(names)+1))
                        if mode=='duplicate case': root[0].set('name',names[1])
                        if mode=='renamed': root[0].set('name','replacement[iosX64]')
                    with warnings.catch_warnings():
                        warnings.simplefilter('ignore',UserWarning)
                        z.writestr(member,E.tostring(root))
        digest=hashlib.sha256(path.read_bytes()).hexdigest()
        if mode=='good':
            assert check(path,digest)=={'desktop': 152, 'iosX64': 125}
        else:
            try: check(path,'0'*64 if mode=='wrong hash' else digest)
            except ValueError as e: print(mode,str(e))
            else: raise AssertionError(mode)
print('13 synthetic controls passed')
