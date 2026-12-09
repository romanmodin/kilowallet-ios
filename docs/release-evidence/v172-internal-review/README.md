# Kilowallet 1.7.2 — internal evidence review, not a release

Review candidate: #81, upstream tag v1.7.2. The source build value 8 is not an Apple build assignment. This directory does not activate a producer, request signing, or authorize distribution. Ignore the historical RC9 manifests and manual signing instructions for this candidate.

From this directory, use Python 3 with trusted local copies. Do not source a manifest or run application code in a credentialed environment.

- `python3 -IB verify_source.py REPOSITORY INTAKE_DIRECTORY` reads the pinned Git object, bundle, engine manifests, and 53 build inputs. The intake directory contains the original ark-, lnd-, and tor-workflow.zip files and the separate release archives in assets/. This does not verify a signed IPA, linked device binaries or a clean build environment.
- `python3 -IB verify_reports.py PR_NUMBER RUN_JSON ARTIFACT_JSON REPORTS_ZIP` requires fresh publisher GitHub API metadata for the run and individual artifact; never use metadata provided by the ZIP. Baseline: #78's 305 iOS simulator cases plus 19 JVM round cases. #79 adds the pending-backup check. #80 and #81 additionally require the busy-writer and pending-seed-removal checks. A reports pass is not a device-build result. Check final run conclusion, merged checkout tree, engine logs, and device build separately.
- `python3 -IB test_reports.py RUN_JSON ARTIFACT_JSON REPORTS_ZIP` uses #79 reports as a positive control and confirms they cannot cover the newer removal cases. The baseline and pins themselves require independent review.

Before producing anything: obtain tagged recovery evidence for interrupted LND scanning and Kiloswap delivery after both relays fail, finish exact-source native checks, independently review the publisher delta and pins, and recheck the Apple inventory. Do not replace the engine or the tag silently. Build only from the reviewed publisher source, separately from protected signing. No public App Store scope.
