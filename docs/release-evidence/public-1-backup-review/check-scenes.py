"""Check the ordered simulator transcript against the publisher's pinned scenario list."""
import re,hashlib,json
from pathlib import Path as P
def check(log,source):
    script=(source/'scripts/ci-screenshots.sh').read_bytes().decode()
    if hashlib.sha256(script.encode()).hexdigest()!='3a522833aa7c8b2216ec3e76150f0677c4dfd415d063835cfdfac85c3ce9480d':raise ValueError('script digest')
    names=re.search(r'^for screen in (.+); do$',script,re.M)[1].split()
    labels=[k for g in re.findall(r'^    ([\w@|-]+)\) expected="',script,re.M) for k in g.split('|')]
    if len(set(names))!=76 or len(names)!=76 or not {'private','history','restore','backup-check'}<=set(labels)<=set(names):raise ValueError('fixture inventory')
    expected=[]
    for name in names:
        expected.extend((name,k) for k in ['startup selected exact case','Compose UI started','simulator selected','ready'])
        if name in labels:expected.append((name,'visible title verified'))
    seen=[];counts={}
    for line in log.splitlines():
        line=re.sub(r'^\d{4}-\d\d-\d\dT[0-9:.]+Z ','',line)
        m=re.fullmatch(r'([\w@-]+): (.+)',line)
        if not m:continue
        n,s=m.groups()
        t=re.fullmatch(r'(startup selected exact case|Compose UI started|ready) after ([1-9]\d*)s',s)
        if t:
            k=t[1]
            counts.setdefault(n,{})[k]=int(t[2])
        elif s=='visible title verified':k=s
        elif s.startswith('simulator selected:'):
            if s!='simulator selected: '+n:raise ValueError('wrong selection '+n)
            k='simulator selected'
        elif n in names and s.startswith(('NOT ready','startup failed','rendered screen did not match','Compose UI marker missing')):raise ValueError('failure '+n)
        else:continue
        seen.append((n,k))
    if seen!=expected:raise ValueError('ordered simulator events differ: %d vs %d'%(len(seen),len(expected)))
    return dict(screens=len(names),visibleChecks=len(labels),events=len(seen),polls=counts)

if __name__=='__main__':
    import sys
    log,source=map(P,sys.argv[1:])
    print(json.dumps(check(log.read_text(encoding='utf-8-sig'),source),sort_keys=True,indent=2))
