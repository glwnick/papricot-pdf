# ADR 0057: The signature vault

Status: accepted, 2026-12-25 (Phase 3 task 10).

## Context

People sign many documents with the same handwritten signature, so the app keeps it (`PLAN.md` section 4.1): drawn, typed or imported from a picture, as a signature or as initials.
A picture of someone's signature is worth protecting more than a list of recent files: it must not be readable from a copy of the app's storage, and some people want it behind their fingerprint.

## Decision

- **A signature is a picture**: a PNG with a transparent background, cropped to its ink, at most 1,500 pixels long (600 to the inch when placed two and a half inches wide).
  One form for all three ways of making it means one way of keeping, showing and placing it.
  - Drawn: strokes of `androidx.ink` with the pressure pen of ADR 0040, drawn again at full size once saved.
  - Typed: one of four handwriting fonts, all under the SIL Open Font License and unmodified: Great Vibes, Dancing Script, Marck Script and Caveat (the last two write Cyrillic).
    Android's own fonts write what these do not have, so every script works.
  - Imported: read once through Android's photo picker, by the reader of stamp pictures (ADR 0046).
- **The paper of a photo is removed in plain Kotlin** (`SignatureCleanup`): the light of the paper is measured in blocks, so a shadow across it does not count as ink; what is darker than its paper becomes ink of one even color, specks far smaller than the ink are dropped, and the rest is cropped.
  A slider says how much is removed, for faint pencils and dirty scans.
  A picture that already has a transparent background is only cropped.
- **Each signature is a file of its own** in `noBackupFilesDir/signatures`, which Android never backs up or moves to another device.
  All of it is sealed with AES-256 in GCM mode, its kind and date included; its id and format are authenticated with it, so a file changed, renamed or swapped is refused.
  The number of files is the only thing storage gives away, and Settings shows it without reading any.
- **The keys are made in the Android Keystore and never leave it.**
  Without the key a file is noise; "Delete all app data" and uninstalling delete keys and files together.
- **The lock is a second key, not a question the app could skip.**
  With "Lock signatures" on, the files are sealed with a key that Android lets the app use only for 60 seconds after the user confirmed it is them: a strong biometric or the screen lock (`BiometricPrompt` from Android 11, the system's credential screen before).
  Turning the lock on or off seals every file again and deletes the key no longer used, so that copies left on the flash memory are lost too.
  The app marks the vault as locked before the first file changes and unmarks it after the last, and finishes a change cut short the next time the vault is read.
  `USE_BIOMETRIC` is a normal permission, granted at install without asking.
- **Removing the device's screen lock destroys the locked key**, as Android does with every such key, and the signatures with it.
  The switch says so before it is turned on.
  Afterwards the vault is unlocked again and says how many signatures it can no longer read.
- **Deleting can be undone** for as long as the message shows: the sealed bytes are put back, which needs no key.
- **Saving on the Signatures screen is asked for, so it works in incognito too**; incognito neither shows nor changes the vault differently.
  A signature made while signing a document (task 11) is kept only if the user says so, and incognito leaves that switch off.
- Pictures of a locked vault leave memory's reach (the view model lets them go) when the signature screens are left.

## Consequences

- `:feature:sign` holds the screens and gets the vault through Hilt (`SigningModule`); `:core:storage` holds the vault, which knows nothing of how signatures are made.
- The list screens of Settings and Signatures share their parts, which moved to `:core:ui` (`ListScreen`).
- The fonts add 1.1 MB to the app, each with its entry in `app/third-party.toml`.
- Tested in: `SignatureVaultTest` (JVM, keys in memory), `SignatureVaultKeystoreTest` (real keys, with a PIN set and removed), `SignatureCleanupTest`, `NewSignatureTest`, `SignaturesScreenTest`, and `SignatureVaultEndToEndTest`, which looks through the app's files and locks the vault with a PIN on Android 9 and 17.
