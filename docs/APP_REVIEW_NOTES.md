# Kilowallet for iPhone 1.0.0 — review information

This version upgrades the existing Kilowallet app. It manages Bitcoin on the BLAKE2b chain (XBT). It does not display or spend the user's on-chain SHA-256 Bitcoin balance. No account or sign-in is required.

To inspect the wallet without funding it, create an empty spending wallet. The home screen includes on-chain, Kilojoin, Lightning and Ark views. Alternatively, on the English welcome screen, tap **Watch a zpub**, paste the public test key below into **zpub / ypub / xpub**, then tap **Watch**. This imports a watch-only account without recovery words or permission to sign. Do not send funds to this public test account. No reviewer needs to provide recovery words or make a purchase.

Public watch-only test key: `zpub6rFR7y4Q2AijBEqTUquhVz398htDFrtymD9xYYfG1m4wAcvPhXNfE3EfH1r1ADqtfSdVCToUG868RvUUkgDKf31mGDtKsAYz2oz2AGutZYs`

On-chain features include SegWit and Taproot, coin controls, external signing via PSBT, and fee bumping. Kilojoin is an optional collaborative on-chain transaction protocol; participants review and sign their own inputs. The Lightning tab runs a node on the iPhone. An optional bridge lets the user pay a SHA-256 Lightning invoice using the BLAKE2b network; the bridge operator handles the swap. Ark is an optional service operated separately by Paperclip Holdings LLC. Kilojoin uses v1–v5 foreground rounds. With Tor running it uses the onion relay or a Tor-routed public-relay fallback; with Tor off it connects directly. This release does not claim asynchronous v6 support. Network functions require connectivity. Background notifications and Ark renewal run only when iOS permits them.

The wallet uses the device Keychain and local authentication. Users can deliberately export a password-protected backup containing recovery material and, where applicable, Ark data and a static Lightning channel backup. These exports can leave the device at the user's direction. Permissions include camera access for QR scanning, local notifications, and background refresh/processing.

## Publisher checks before submitting
- Use the exact qualified signed 1.0 build, actual device screenshots and the current App Store record. Supply only verified review/demo material. TestFlight approval is separate from public approval.
- Review the bridge, relay, watchtower, price and Ark disclosures in PRIVACY.md. Never reuse the 0.4 privacy responses without checking the 1.0 data flows.
- For build 30, App Store Connect records `usesNonExemptEncryption: false`. See [the publisher’s U.S. questionnaire record](EXPORT_COMPLIANCE.md). Before submitting a replacement, verify its packaged Info.plist, cryptographic components, territories and App Store Connect build record; do not carry forward a legal determination from build 30.
- Historical 0.4.1 notes are retained separately; they do not describe this release.
