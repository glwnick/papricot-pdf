# Making a release

Papricot is published on Google Play as an app bundle.
Uploads, the store's forms and the signing key are the publisher's; `docs/adr/0032-play-release.md` has the reasons for each step.

## Before

- [ ] `scripts/check-all.sh --device` passes on the commit to release, with the phone and the low-end emulator running.
- [ ] `scripts/phone-benchmarks.sh` passes on a real phone.
- [ ] A TalkBack pass on a real phone.
- [ ] Every document the release touches was opened in another reader, such as Adobe Acrobat: annotated, filled, signed, redacted.
- [ ] `docs/PRIVACY.md`, `docs/STORE.md` and the README describe what the version does, and no more.

## The version

1. In `app/build.gradle.kts`, raise `versionName` (semantic versioning) and raise `versionCode` by one, as Google Play refuses a code it has seen.
2. In `docs/releases.md`, write the "What's new" text of the version, at most 500 characters.
3. If the screens changed, take the pictures again: `scripts/store-shots.sh phone` and `scripts/store-shots.sh tablet`.
4. Commit, and push, so that the source of the build is public before anyone can install it: the AGPL asks for that.

## The bundle

Signing needs the upload key, which stays outside the repository:

```bash
export PAPRICOT_UPLOAD_KEYSTORE=/path/to/papricot-upload.jks
export PAPRICOT_UPLOAD_KEY_ALIAS=upload
scripts/build-release.sh
```

The script asks for the key's password, builds `app/build/outputs/bundle/release/app-release.aab` from the committed tree, and checks it: permissions, target version, native libraries, symbols and the signature.
It prints the commit and the bundle's SHA-256; both go into `docs/releases.md`.

`scripts/build-release.sh --unsigned` builds and checks the same bundle without a key, for anyone.

## The upload

1. Upload the bundle to **Internal testing** and install it from Google Play on a real phone.
2. Open a few documents, edit and save one, and update over the version before it, to see that the recent documents and signatures are still there.
3. Promote it to closed testing or production, with the text from `docs/releases.md`.
4. Tag the commit `v` and the version, and push the tag.

## If something is wrong

A release cannot be taken back, only followed by a newer one: stop the rollout in the Play Console, fix the problem with a test that failed first, and release the next version code.

If the upload key is lost, Google Play's support can reset it; the key that signs what people install is Google's.
