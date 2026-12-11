# ADR 0032: Releasing on Google Play

Status: accepted, 2026-12-09 (the app goes on Google Play, free, with no ads and no payments).

## Context

The app is published on Google Play only (`PLAN.md` section 10), free, with no ads, no payments and no limits (section 12).
Google Play takes app bundles (AAB) signed with an upload key, and signs what users install with an app signing key it keeps (Play App Signing, required for new apps).
It asks for a store listing (title, descriptions, icon, feature graphic, screenshots), a privacy policy address, and answers about ads, data safety, content rating and target audience.
The publisher's other apps on Google Play (Call Hole, Pod Digger) set the pattern: an upload key kept outside the repository, a script that builds and checks the bundle, the listing and the console answers in `docs/STORE.md`, the privacy policy in `docs/PRIVACY.md` and on `gn33.eu`.
The publisher alone handles the keys and their passwords; no tool or script in the repository stores them.
The app is AGPL, so whoever gets it must be able to get its source.

## Decision

### Signing and the bundle

- **Play App Signing with an upload key.** The publisher makes the upload key with `keytool` and keeps it outside the repository, with offline backups.
  A lost upload key can be reset through Google Play's support; the app signing key, which could not be, never leaves Google.
  This replaces the self-held release key of `PLAN.md` section 9 for the Play build.
- **The key reaches the build only through environment variables** (`PAPRICOT_UPLOAD_KEYSTORE`, `PAPRICOT_UPLOAD_KEY_ALIAS` and the two passwords), read by the application convention plugin, and only `scripts/build-release.sh` sets them: it asks for the password without echoing it and keeps it out of Gradle's configuration cache.
  Every other build, the reproducible build included (which unsets them), stays unsigned.
- **`scripts/build-release.sh`** builds `app-release.aab` from a clean, committed tree and checks it before upload: target SDK at least 36 (Google Play's rule since 2026-08-31), no permission beyond the allowlist, not debuggable, the R8 mapping and native symbols inside, every native library 16 KB aligned and hardened, and the signature.
  It prints the commit and the bundle's SHA-256, which go into `docs/releases.md` with each upload, so every build on Google Play has its source.
  `--unsigned` builds and checks the same bundle without the key.
- **Native symbols** (`debugSymbolLevel = SYMBOL_TABLE`) go into the bundle's metadata, never into the app, so the crash and freeze reports Google Play gives the publisher (from users who allowed diagnostics to Google) show function names.
  The mapping file is there too; neither holds a build path (checked).
- **The bundle is reproducible too:** `scripts/check-reproducible.sh` now builds the APK and the bundle twice and requires both pairs to match.
- **Versions:** semantic `versionName` in `app/build.gradle.kts`, starting at 0.1.0; `versionCode` goes up by one with every upload, as Google Play refuses a code it has seen.

### The listing and the console answers

- **`docs/STORE.md`** holds the title, short and full descriptions, screenshot captions and every Play Console answer: free (which can never become paid), no ads, no in-app products, Data safety "no data collected or shared", no advertising ID, no sensitive permissions, content rating for a reader, target audience 13 and over, non-trader status.
  The texts say "reader" only until the app edits: promising features the uploaded version lacks breaks Google Play's metadata policy.
- **`docs/PRIVACY.md`** is the privacy policy, in the publisher's voice, the text of `https://gn33.eu/papricot/privacy.html`; About links to that address through the same confirmation as every other address.
- **`scripts/check-store-listing.py`**, a gate of `scripts/check-all.sh` with a self-test, checks Google Play's limits on the texts and pictures, that no other product is named, and that the policy and About still make the same promises.

### Pictures

- **`store/icon.svg`** and **`store/feature_graphic.svg`** are drawn to PNGs by `scripts/store-art.sh`; the icon is the launcher icon on its apricot background, as a full square that Google Play masks itself.
- **Screenshots are taken, not drawn:** `scripts/store-shots.sh phone|tablet` writes made-up documents (`tools/store/make_demo_documents.py`: the project's own words and painted pictures, so no real product, person or publication appears) into Downloads, tidies the status bar, and runs `StoreScreenshots` in `:e2e`, which opens them through the system picker and walks through home, reading, search, the table of contents, night mode and the privacy settings as a user would.
  The test is skipped unless the script asks for it (`-e storeShots true`), so the device gate does not take pictures.

### Source code

- The About screen links to the repository; it must be public, or the source offered otherwise, before a build reaches anyone outside the publisher's own testing (AGPL section 6).
- The repository never asks for money: no `FUNDING.yml` (which shows GitHub's Sponsor button), no donation link in the README, and no public `.github` repository on the publisher's account, whose `FUNDING.yml` GitHub would show here too.
  Google Play forbids an app or its listing to lead to a payment outside its billing, donations included, even through a page it links to, and both the About screen and `gn33.eu/papricot/` link here.
  `scripts/check-store-listing.py` fails on a `FUNDING.yml` or a request for money in the README; the account-wide file is outside the repository, so it is a rule only.

## Consequences

- One script builds what goes to Google Play, the same way each time, and refuses a bundle Google Play or the privacy policy would not accept.
- The upload key and its password never touch the repository, or a Gradle cache.
- The listing, the policy, the About screen and the console answers are checked to agree on the promises that matter, so a change to one that breaks another fails the gate.
- Taking screenshots again after a UI change is one command per device type.
- The reproducible check takes a little longer, as it builds the bundle too.

## Alternatives considered

- **A self-held app signing key (no Play App Signing):** not offered for new apps on Google Play.
- **Signing keys in `~/.gradle/gradle.properties`:** every Gradle build would then sign, the reproducible check included, and the password would sit in a file; environment variables set by one script keep the key out of every other build.
- **Fastlane for the listing and uploads:** a Ruby tool chain and an upload credential for one person's occasional uploads; the console's own forms are enough, and uploads are the publisher's public action anyway.
- **Screenshots of real-world PDFs from the test corpus:** their authors did not agree to appear in an advertisement, and some name real organizations.
