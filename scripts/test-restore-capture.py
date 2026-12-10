import subprocess,unittest
from pathlib import Path
S=Path(__file__).with_name('ci-screenshots.sh').read_text()
F=S[S.index('  expected=""'):S.index('    rendered=false')]
class RestoreCaptureTest(unittest.TestCase):
 def args(self, screen):
  r=subprocess.run(['bash','-c','set -eu; SHOT=fixture.png; screen="$1"; '+F+'printf "%s\\n" "${check_args[@]}"; fi','test',screen],text=True,capture_output=True,check=True)
  return r.stdout.splitlines()
 def ark_capture(self, frames):
  # Exercise the capture loop without a simulator. Each recapture advances one frame.
  loop=S[S.index('  expected=""'):S.index('  if [ "$base" = ln-live ]; then',S.index('  expected=""'))]
  fixture="""
set -euo pipefail
SHOT=ark.png; screen=ark; CHECKER=check; failures=0; UDID=demo; frame=0
frames=("$@")
check() { [[ "$1" == ark.png && "${frames[frame]}" == *"$2"* ]]; }
sleep() { :; }
xcrun() { frame=$((frame + 1)); }
capture_failure_diagnostics() { echo "diagnostic:$1"; }
"""
  return subprocess.run(['bash','-c',fixture+loop+'echo "failures=$failures"', 'test',*frames],
                        text=True,capture_output=True,check=True).stdout.splitlines()
 def test_ark_rejects_stale_welcome_after_ready_marker(self):
  self.assertEqual(self.ark_capture(['Restore from words']*4),
                   ['ark: rendered screen did not match readiness marker','diagnostic:rendered','failures=1'])
 def test_ark_waits_for_warning_panel(self):
  self.assertEqual(self.ark_capture(['Restore from words','Before you use Ark']),
                   ['ark: visible title verified','failures=0'])
 def test_restore_requires_actual_form(self):
  self.assertEqual(self.args('restore'),['fixture.png','I also used a passphrase'])
 def test_welcome_cannot_satisfy_restore(self):
  words='Kilowallet Hot wallet Its recovery words are generated on this device. Restore from words Watch wallet'
  self.assertFalse(all(x.lower() in words.lower() for x in self.args('restore')[1:]))
 def test_restore_fixture_satisfies_required_words(self):
  words='Restore from words recovery words 0 words I also used a passphrase RESTORE'
  self.assertTrue(all(x.lower() in words.lower() for x in self.args('restore')[1:]))
 def test_request_retains_uri_check(self):
  self.assertEqual(self.args('request'),['fixture.png','Requested amount','?chain=xbt&amount=0.00120000'])
if __name__=='__main__': unittest.main()
