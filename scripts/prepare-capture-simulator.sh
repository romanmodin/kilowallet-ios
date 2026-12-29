#!/bin/bash
# The runner is disposable. Create only the exact synthetic capture device.
set -euo pipefail
: "${KW_CAPTURE_RUNTIME:?}" "${KW_CAPTURE_MODEL:?}" "${KW_CAPTURE_DEVICE_TYPE:?}" "${GITHUB_ENV:?}"
xcrun simctl list devicetypes -j | python3 -c 'import json,os,sys; types=json.load(sys.stdin)["devicetypes"]; expected=os.environ["KW_CAPTURE_DEVICE_TYPE"]; sys.exit(0 if sum(x.get("identifier")==expected for x in types)==1 else "Required capture hardware type unavailable")'
created=$(xcrun simctl create "$KW_CAPTURE_MODEL" "$KW_CAPTURE_DEVICE_TYPE" "$KW_CAPTURE_RUNTIME")
selected=$(xcrun simctl list devices available -j | KW_CAPTURE_UDID="$created" python3 scripts/select-capture-simulator.py)
test "$selected" = "$created"
printf 'KW_CAPTURE_UDID=%s\n' "$created" >> "$GITHUB_ENV"
echo "Created and verified exact disposable capture simulator: $KW_CAPTURE_MODEL"
