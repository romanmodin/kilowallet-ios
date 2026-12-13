"""Additional release evidence checks. Never substitutes for source gates or phone testing."""
import json,re,sys
from pathlib import Path
from zipfile import ZipFile
def check_engines(log):
    patterns={
      'arkBackupRestored':r'KW ark-live: backup round trip: file [1-9][0-9]* bytes, db [1-9][0-9]* bytes, wal [0-9]+, derived true; after restore: .*ArkModel\.View\.Ready',
      'lightningUsesTor':r'KW ln-live: node running, Tor in LND: true, SOCKS [1-9][0-9]*',
      'onionPeerConnected':r'KW ln-live: connect Kilombino by onion: OK; peers \{[^\n]*\.onion:9735',
      'watchtowerRegistered':r'KW ln-live: towers \[\([^\n]*\.onion:9911\], true\)',
      'emptyChannelBackupRpc':r'KW ln-live: own channel backup [1-9][0-9]* bytes; RestoreChannelBackups by RPC: OK',
      'coinjoinRelayThroughTor':r'KW tor-live: pool list through Tor via (?:onion|wss over Tor): [0-9]+ pool\(s\)(?:\r?\n|$)',
      'torStarted':r'KW tor-live: Tor SOCKS port [1-9][0-9]* ',
    }
    checks={k:bool(re.search(v,log)) for k,v in patterns.items()}
    tls=re.findall(r'KW tor-live: Electrum through Tor: ([^\n]+)',log)
    checks['electrumEvidencePresent']=bool(tls)
    return {'checks':checks,'passed':all(checks.values()),'electrumResult':tls,
            'physicalPhoneTested':False,'fundedChannelRestoreTested':False,
            'note':'Empty-channel RPC and tower registration do not prove funded recovery or accepted tower backups. Inspect Electrum result separately; a rejected unapproved certificate is not a successful scan.'}
def check_directory(directory):
    # Each simulator launch owns one stdout file. Diagnostic and unrelated logs
    # cannot supply a missing success from this launch.
    evidence = []
    completion = []
    for probe in ('ark-live', 'ln-live', 'tor-live'):
        path = directory / (probe + '.log')
        if not path.is_file():
            continue
        prefix = 'KW ' + probe + ': '
        for line in path.read_text().splitlines():
            if not line.startswith(prefix):
                continue
            if probe == 'ln-live' and line.startswith(prefix + 'native qualification completed:'):
                completion.append(line)
            evidence.append(line)
    result = check_engines("\n".join(evidence))
    successful = 'KW ln-live: native qualification completed: true'
    lightning = [line for line in evidence if line.startswith('KW ln-live: ')]
    result['lightningProbeCompleted'] = completion == [successful] and lightning[-1:] == [successful]
    result['passed'] = result['passed'] and result['lightningProbeCompleted']
    return result

if __name__ == '__main__':
    result = check_directory(Path(sys.argv[1]))
    print(json.dumps(result, indent=2))
    sys.exit(not result['passed'])
