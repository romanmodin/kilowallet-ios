Qualification pins for the public 1.0 replacement in PR 88. The submitted build 30 stays selected until a replacement qualifies. No replacement build is assigned.

After the exact product run finishes, independently retrieve its run, job, full job log and git commit for the actual checkout. Use check-checkout.py RUN.json JOB.json MERGE.json JOB.log RUN_ID ATTEMPT JOB_ID. A successful simulator step alone cannot qualify the device archive. Verify the reports artifact belongs to the same attempt and matches its GitHub digest, then use check-native-cases.py REPORTS.zip SHA256 to require 35 executed simulator cases.

After a replacement build number is independently reserved, apply check-package.py PATH ipa|archive AUTHENTICATED_SHA256 RESERVED_BUILD to each artifact. It checks the app identity and all seven localized resources and the privacy manifest. These checks alone do not prove the source of an executable, authorize signing, establish privacy questionnaire answers or permit a change to App Review. Keep the protected source-to-archive and signing receipts.

Unsigned archive handoff: only after independent product and producer review and protected reservation of a build above 30, invoke produce-unsigned.sh in an ephemeral GitHub-hosted macOS job in the publisher repository without signing identities or Apple credentials. Stage the verified read-only LND artifact at RUNNER_TEMP/public-1-lnd-artifact.zip. The script checks the clean candidate source and resource digests, archives for iphoneos, and checks archive identity, contents and packaged resources. Authenticate the archive run and its artifact digest independently before signing. This proposal does not dispatch a workflow or replace build 30.

The handoff check also reads the executable and its dSYM from the ZIP without extracting or executing them. It requires thin arm64 Mach-O files for the iOS device platform and matching nonzero build UUIDs. A UUID identifies matching debug symbols; it cannot establish the source revision, archive digest, reservation or review approval.

Check every camera purpose string in the authenticated archive and again in the signed IPA using check-packaged-camera.py ZIP_PATH AUTHENTICATED_SHA256 archive|ipa RESERVED_BUILD CLEAN_PR88_SOURCE. Require all eight locales. No replacement build is currently assigned.

The native and desktop receipts must bind the wallet preservation tests to the exact product commit before signing review. No distribution archive or Apple build number has been assigned to this candidate.

The unsigned archive must contain the pinned arm64 Tor framework binary at the executable's framework search path. The producer records that digest and verifies the app requires the framework. A changed binary (including a new Xcode stripping transformation) requires separate inspection; do not reuse this unsigned-byte comparison after signing.

PR 88 requires check-app-cases.py REPORTS.zip GITHUB_SHA256_HEX after authenticating the checkout and artifact. Expect the PR 83 inventory plus seven common pending-payment cases: 135 desktop and 108 iOS simulator app tests, including 35 focused iOS checks. Synthetic fixtures cannot substitute for native reports.

PR 88 requires English and Spanish Lightning and Ark panels. Check all 340 ordered simulator events, including 36 visible checks. The pool creation viewport alone cannot establish the v6 setting.

Verified native run: [48448457361, attempt 1](https://github.com/romanmodin/kilowallet-ios/actions/runs/48448457361), job 148818189451. The unsigned iPhone device build passed. The simulator and desktop reports contain 108 and 135 executed app cases respectively, including 35 focused simulator cases. The synthetic Ark wallet returned to Ready after backup and restore. The 76 simulator scenes include 36 visible-title checks; these are not physical-device tests. The device build log is not a distribution archive. See candidate.json and native-receipt.json for checkout and artifact identities.
