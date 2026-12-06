RC8 internal TestFlight only. The checkout verifier binds the product PR, base, head, tree, native run, attempt and job. Independently authenticate the GitHub reports ZIP from that job before running check-native-cases.py: all 19 named simulator cases must pass. Also require its engine/runtime and unsigned device build receipts. Use check-package.py only after independently authenticating the publisher archive or IPA from the reviewed producer and separately reserving the Apple build number; matching resources alone cannot identify its source. No signature, upload, external group or public submission is authorized by these checks.

This branch also carries the exact persisted-round JVM regression from the previous RC8 review (#32). Record its result separately: CI on this pin-review branch cannot qualify the product source in #51.

For the unsigned RC8 archive only, stage the verified LND artifact at RUNNER_TEMP/rc8-lnd-artifact.zip on an ephemeral GitHub-hosted macOS runner in the publisher repository with no Apple credentials. After independent review and protected build-number reservation, use produce-unsigned.sh. It checks #51’s clean product source (not this pin/test branch), tree, all engine manifests, translations, privacy and internal-only scope before the build, and checks the resulting archive. Authenticate the exact producer run and artifact independently before signing; this branch does not reserve, sign, dispatch or upload.

For PR #51, authenticate the native job and replay its pinned runtime checker on its own report ZIP. Require all nine checks, including exactly one completed Lightning probe and successful onion, tower and backup RPC outcomes. Do not reuse PR #46 evidence.

For product commit ce62df4, download the attempt logs from GitHub's run/attempt endpoint, the exact job metadata, a complete REST artifact inventory, and the three ZIPs using their individual artifact IDs. Use the job logs and REST checkout commit with check-checkout.py first. Confirm the attempt has exactly one job with that name and ID before supplying its step-log archive. Then run:

    python3 check-final-outputs.py job.json artifacts.json attempt.zip artifact-directory

This verifies all three action outputs from the successful named receipt step against the REST records and downloaded bytes. A missing receipt in a prior run cannot be reconstructed from the artifact list. Check the 19 native cases, nine actual simulator outcomes, screenshot PNGs, unsigned device log and persisted-round regression independently. No signing approval follows from the output receipt.

The native and desktop receipts in this directory bind the wallet preservation tests to the current product commit. No distribution archive or Apple build number has been assigned to this candidate.
