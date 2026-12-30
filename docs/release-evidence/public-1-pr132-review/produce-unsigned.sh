#!/bin/bash
# Called only from a separately reviewed, ephemeral, read-only, credentials-isolated build job.
# Caller must first verify native/visual receipts, approval and an unused, reserved Apple build.
set -euo pipefail
umask 077
source_sha=c00f0d35fc2544db4c9302dc6075e8e64968ecd8
source_tree=9f68145e7a065282f96c4adb2838b343a07acd73
helper=$(cd "$(dirname "$0")" && pwd)
python3 -IB "$helper/check-product-receipt.py"
number=${1:?expected the publisher-reserved build number}
[[ "$number" =~ ^[1-9][0-9]*$ ]]
python3 -I -c 'import sys; sys.exit(0 if int(sys.argv[1]) > 30 else 1)' "$number"
[[ "$(uname -s)" = Darwin && "${GITHUB_ACTIONS:-}" = true && "${RUNNER_ENVIRONMENT:-}" = github-hosted && "${GITHUB_REPOSITORY:-}" = romanmodin/kilowallet-ios ]]
[[ -n "${RUNNER_TEMP:-}" && -d "$RUNNER_TEMP" && -n "${GITHUB_RUN_ID:-}" && -n "${GITHUB_RUN_ATTEMPT:-}" ]]
# Secondary checks; absence of a named variable is not a substitute for job-level separation.
[[ -z "${TEAM_ID:-}${APP_STORE_CONNECT_API_KEY_CONTENT:-}${MATCH_PASSWORD:-}" ]]
identities=$(security find-identity -v -p codesigning)
grep -Eq '^[[:space:]]*0 valid identities found' <<< "$identities"
unset GH_TOKEN GITHUB_TOKEN
[[ "$(xcodebuild -version)" = "$(printf 'Xcode 26.3\nBuild version 17C529')" ]]
[[ "$(xcrun --sdk iphoneos --show-sdk-version)" = 26.2 && "$(xcrun --sdk iphoneos --show-sdk-build-version)" = 23C57 ]]
root=$(mktemp -d "$RUNNER_TEMP/kilowallet-unsigned.XXXXXXXX")
receipt="$root/handoff"
mkdir "$receipt"
git -c core.hooksPath=/dev/null clone --no-checkout https://github.com/romanmodin/kilowallet-ios.git "$root/source"
git -C "$root/source" -c core.hooksPath=/dev/null checkout --detach "$source_sha"
cd "$root/source"
[[ "$(git rev-parse HEAD)" = "$source_sha" && "$(git rev-parse 'HEAD^{tree}')" = "$source_tree" ]]
python3 -IB "$helper/verify-source.py" "$PWD" "$helper" d4440aa2803e99f07bcecb0759bce63a03895b8eb1dcde96b6c39cec5001f564 > "$receipt/source-file-count.txt"
# Public release downloads for Ark and Tor need no Actions token.
outer="$RUNNER_TEMP/public-1-lnd-artifact.zip"
inner="$root/Lndmobile.xcframework.zip"
outer_hash=cfbbb75ae1255c88bcd46d7e196f97bf2b8d90662b3aba8594c675482e660319
inner_hash=321a3496ff31439005fb5c022fa3f695e11a0d8efb86e2e25a01b059769dde2a
grep -Fxq 'artifact_id=13926151586' lnd-engine/ENGINE
grep -Fxq "artifact_sha256=$outer_hash" lnd-engine/ENGINE
grep -Fxq "sha256=$inner_hash" lnd-engine/ENGINE
echo "$outer_hash  $outer" | shasum -a 256 -c -
unzip -p "$outer" build/lnd/Lndmobile.xcframework.zip > "$inner"
echo "$inner_hash  $inner" | shasum -a 256 -c -
mkdir -p iosApp/Frameworks
test ! -e iosApp/Frameworks/Lndmobile.xcframework
unzip -q "$inner" -d iosApp/Frameworks
test -d iosApp/Frameworks/Lndmobile.xcframework
for engine in ark tor; do ./scripts/fetch-engine.sh "$engine"; done
python3 -IB "$helper/check-device-inputs.py" "$PWD/iosApp/Frameworks" > "$receipt/engine-device-inputs.json"
archive="$root/Kilowallet.xcarchive"
xcodebuild -project iosApp/iosApp.xcodeproj -scheme iosApp -configuration Release \
  -sdk iphoneos -destination 'generic/platform=iOS' -derivedDataPath "$root/dd" \
  -archivePath "$archive" MARKETING_VERSION=1.0.0 CURRENT_PROJECT_VERSION="$number" CODE_SIGNING_ALLOWED=NO \
  CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY='' DEVELOPMENT_TEAM='' archive >"$root/archive.log" 2>&1
app="$archive/Products/Applications/Kilowallet.app"
xcrun lipo "$app/Kilowallet" -verify_arch arm64
python3 -I "$helper/check-unsigned-bundle.py" "$app" "$number"
ditto -c -k --norsrc --noextattr --keepParent "$archive" "$receipt/Kilowallet.xcarchive.zip"
(cd "$receipt" && shasum -a 256 Kilowallet.xcarchive.zip > SHA256SUMS)
python3 -I "$helper/check-archive-handoff.py" "$receipt/Kilowallet.xcarchive.zip" \
  "$(cut -d' ' -f1 "$receipt/SHA256SUMS")" "$number" > "$receipt/archive-check.json"
python3 -I "$helper/check-embedded-tor.py" "$receipt/Kilowallet.xcarchive.zip" "$(cut -d' ' -f1 "$receipt/SHA256SUMS")" > "$receipt/embedded-tor.json"
python3 -I "$helper/check-package.py" "$receipt/Kilowallet.xcarchive.zip" archive "$(cut -d' ' -f1 "$receipt/SHA256SUMS")" "$number" > "$receipt/packaged-resources.json"
python3 -I "$helper/check-packaged-camera.py" "$receipt/Kilowallet.xcarchive.zip" "$(cut -d' ' -f1 "$receipt/SHA256SUMS")" archive "$number" "$root/source" > "$receipt/packaged-camera.json"
python3 -IB "$helper/archive-content/check-archive-content132.py" "$receipt/Kilowallet.xcarchive.zip" "$(cut -d' ' -f1 "$receipt/SHA256SUMS")" "$number" > "$receipt/archive-content132.json"
python3 -I - "$receipt" "$number" "$source_sha" "$source_tree" "$helper" <<'PY'
import hashlib, json, os, sys
from pathlib import Path
p=Path(sys.argv[1])
helper=Path(sys.argv[5])
data=dict(nativeFullReceiptSha256=hashlib.sha256((helper/"native-full-receipt.json").read_bytes()).hexdigest(),sourceManifestSha256=hashlib.sha256((helper/"source-manifest.json").read_bytes()).hexdigest(),engineReceiptSha256=hashlib.sha256((helper/"engine-receipt-132.json").read_bytes()).hexdigest(),sourceCommit=sys.argv[3],sourceTree=sys.argv[4],bundleId="com.kilombino.kilowallet",marketingVersion="1.0.0",build=sys.argv[2],run=os.environ["GITHUB_RUN_ID"],attempt=os.environ["GITHUB_RUN_ATTEMPT"],archiveSha256=(p/"SHA256SUMS").read_text().split()[0],signed=False,uploaded=False)
(p/"receipt.json").write_text(json.dumps(data,sort_keys=True,indent=2)+"\n")
PY
cp "$root/archive.log" "$receipt/archive.log"
(cd "$receipt" && shasum -a 256 archive.log archive-check.json embedded-tor.json packaged-resources.json packaged-camera.json archive-content132.json engine-device-inputs.json source-file-count.txt receipt.json > HANDOFF-SHA256SUMS)
echo "Unsigned handoff: $receipt"
