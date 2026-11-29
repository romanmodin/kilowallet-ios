# RC8 internal TestFlight preparation

This is a review record, not an input authorizing a deployment. The source to qualify is the commit in candidate.json, not this documentation branch. A new source or run attempt needs a new receipt. The published upstream 0.4.1 (6) IPA is comparison evidence only.

The existing RC7 bridge at the pinned coordinator revision cannot be reused with just a new SHA. In build-kilowallet.yml the sign job imports the distribution identity and then runs xcodebuild archive on the app checkout. Its Xcode shell phase invokes Gradle. Likewise the existing beta planner includes an external group. Neither path satisfies RC8's scope.

Before approving signing:

1. From the exact native run, bind the actual checkout tree, test XML, screenshots and engine runtime outcomes to the reviewed source. A device build log alone is not a package. Inspect History, including its labeled transaction and fee presentation.
2. Verify the app-wide Apple build inventory and the tag ledger. Reserve an unused publisher build number via the protected process. Do not use upstream build 6 or infer a free number from build 30.
3. Produce the unsigned device archive on a clean publisher runner without Apple credentials. Record the producer, source tree, engine digests, Xcode/SDK, archive artifact ID and SHA-256. Verify the actual archive plist identifies the expected bundle, version and allocated build. Do not distribute the upstream archive.
4. Have a fresh protected runner verify the reviewed archive digest and structure before signing/export. It must not check out the app, invoke project build phases, or execute anything supplied by the archive. Verify signed entitlements, bundle identity, exported IPA hash and the internal-only distribution setting before upload.
5. Bind the processed Apple build UUID to the signed receipt. Check that the exact build is available to Kilowallet Internal, no external group is assigned, and build 30's public review remains untouched. No beta-review submission or App Store mutation is authorized for RC8.
