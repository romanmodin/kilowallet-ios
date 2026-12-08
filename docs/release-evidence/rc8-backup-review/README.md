RC8 internal TestFlight only. The checkout verifier binds the product PR, base, head, tree, native run, attempt and job. Independently authenticate the GitHub reports ZIP from that job before running check-native-cases.py: all 19 named simulator cases must pass. Also require its engine/runtime and unsigned device build receipts. Use check-package.py only after independently authenticating the publisher archive or IPA from the reviewed producer and separately reserving the Apple build number; matching resources alone cannot identify its source. No signature, upload, external group or public submission is authorized by these checks.

This branch also carries the exact persisted-round JVM regression from the previous RC8 review (#32). Record its result separately: CI on this pin-review branch cannot qualify the product source in #70.

For the unsigned RC8 archive only, stage the verified LND artifact at RUNNER_TEMP/rc8-lnd-artifact.zip on an ephemeral GitHub-hosted macOS runner in the publisher repository with no Apple credentials. After independent review and protected build-number reservation, use produce-unsigned.sh. It checks #70’s clean product source (not this pin/test branch), tree, all engine manifests, translations, privacy and internal-only scope before the build, and checks the resulting archive. Authenticate the exact producer run and artifact independently before signing; this branch does not reserve, sign, dispatch or upload.

For PR #70, authenticate the native job and replay its pinned runtime checker on its own report ZIP. Require all nine checks, including exactly one completed Lightning probe and successful onion, tower and backup RPC outcomes. Do not reuse PR #51 evidence.

For product commit de2b6f0, download the attempt logs from GitHub's run/attempt endpoint, the exact job metadata, a complete REST artifact inventory, and the three ZIPs using their individual artifact IDs. Use the job logs and REST checkout commit with check-checkout.py first. Confirm the attempt has exactly one job with that name and ID before supplying its step-log archive. Then run:

    python3 check-final-outputs.py job.json artifacts.json attempt.zip artifact-directory

This verifies all three action outputs from the successful named receipt step against the REST records and downloaded bytes. A missing receipt in a prior run cannot be reconstructed from the artifact list. Check the 19 native cases, nine actual simulator outcomes, screenshot PNGs, unsigned device log and persisted-round regression independently. No signing approval follows from the output receipt.

The PR #70 reports must also pass all 63 named iOS cases and the named persisted-vote JVM case. From this directory, pass the GitHub run metadata, the individual reports artifact record from the authenticated inventory, and its ZIP:

    python3 check-wallet-cases.py required-wallet-cases.json run.json reports-artifact.json reports.zip

The staged-backup cases cover unreadable replacement data and encrypted re-export after restart. desktop-wallet-tests.json includes 127 passing app desktop cases from this product run. runtime-checks.json records the nine simulator outcomes; Electrum refused an unapproved certificate. No funded recovery or physical-device test is claimed. No Apple build has been assigned.

Before signing, the producer checks that the unsigned publisher archive embeds the reviewed arm64 Tor device binary and that Kilowallet loads it through its Frameworks runpath. The upstream RC8 IPA matches this device slice; that comparison does not qualify the publisher archive or replace source and pin reviews. The producer writes the result to embedded-tor.json.
