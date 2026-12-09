# Kilowallet 1.7.2 — internal evidence review, not a release

Review candidate: #81, upstream tag v1.7.2. The source build value 8 is not an Apple build assignment. This directory does not activate a producer, request signing, or authorize distribution. Ignore the historical RC9 manifests and manual signing instructions for this candidate.

From this directory, use Python 3 with trusted local copies. Do not source a manifest or run application code in a credentialed environment.

- `python3 -IB verify_source.py REPOSITORY INTAKE_DIRECTORY` reads the pinned Git object, bundle, engine manifests, and 53 build inputs. The intake directory contains the original ark-, lnd-, and tor-workflow.zip files and the separate release archives in assets/. This does not verify a signed IPA, linked device binaries or a clean build environment.
- `python3 -IB verify_reports.py PR_NUMBER RUN_JSON ARTIFACT_JSON REPORTS_ZIP` requires fresh publisher GitHub API metadata for the run and individual artifact; never use metadata provided by the ZIP. Baseline: #78's 305 iOS simulator cases plus 19 JVM round cases. #79 adds the pending-backup check. #80 and #81 additionally require the busy-writer and pending-seed-removal checks. A reports pass is not a device-build result. Check final run conclusion, merged checkout tree, engine logs, and device build separately.
- `python3 -IB test_reports.py RUN_JSON ARTIFACT_JSON REPORTS_ZIP` uses #79 reports as a positive control and confirms they cannot cover the newer removal cases. The baseline and pins themselves require independent review.

Before producing anything: obtain tagged recovery evidence for interrupted LND scanning and Kiloswap delivery after both relays fail, finish exact-source native checks, independently review the publisher delta and pins, and recheck the Apple inventory. Do not replace the engine or the tag silently. Build only from the reviewed publisher source, separately from protected signing. No public App Store scope.

### Completed unsigned iPhone jobs

Run `python3 -IB verify_device.py PR_NUMBER CAPTURE_DIR` only after CI finishes. For PR 80 the trusted GitHub API inputs in CAPTURE_DIR are 80-run.json, 80-jobs.json (the run's jobs endpoint), 80.log (the single job's raw log), and 80-commit.json (Git commit API response for the merge SHA printed by checkout). Supply 80-reports.json and 80-release-build-log.json (individual artifact metadata from the run) plus their matching .zip files. Change the prefix for other pinned PRs. Keep raw logs private. Use `python3 -IB test_device.py CAPTURE_DIR` for the #80 negative controls.

This binds the checkout to both parents and the expected tree and checks the unsigned arm64 build log. It does not authenticate arbitrary local JSON, prove hardware execution, or replace runtime review.

### Candidate receipt

[native-81.json](native-81.json) records the unsigned build of the application at #81, **not** a build of the evidence branch. Compare its fields with the output of verify_device.py for 81. The checker also requires all three framework digests in the job log, the unit-test step and live runtime validation. Verify the separate screenshot ZIP against its artifact metadata and the two screenshot fields. The remaining scope and limitations are reviewer notes.

The optional approved-certificate live scan was skipped. Electrum rejected an untrusted fingerprint. The simulator did demonstrate Ark backup restoration, an empty-channel backup RPC, Tor connectivity, an onion peer and tower registration. None of these demonstrates successful chain sync, a funded restore or on-phone execution.
