<!--
SPDX-FileCopyrightText: 2026 The Papricot Authors
SPDX-License-Identifier: AGPL-3.0-or-later
-->

# 0060. Certificates to sign with

- Status: accepted
- Date: 2026-12-25

## Context

A digital signature (ADR 0059) needs a certificate and its private key.
People have them as a PKCS#12 file (`.p12`, `.pfx`) from whoever issued it, or installed in Android already, as work devices do.
Those who have none may still want a document that shows when it was changed.
A private key signs in its owner's name wherever it is copied to, so it needs more care than anything else the app keeps.

## Decision

- **Keys are only ever in the Android Keystore**, in hardware where the device has it.
  A key from a file is imported into it, one made in the app is made in it, and from then on it signs but is given to nobody, the app included.
  This is stronger than keeping the file sealed with a Keystore key, as the plan first had it: that one would be in the app's memory each time it signs.
  The certificates are kept with their keys, so there is no file of the app's to protect or to lose.
- **The password of a file is used once** and wiped; the file's bytes stay in memory only until the password was right or the question was left.
  A file without a password is imported without a question.
- **BouncyCastle reads PKCS#12 files, not Android**: Android 9 does not know the protection today's programs use (AES with PBKDF2 and SHA-256).
  `Pkcs12File` uses its structures and lightweight ciphers, with no security provider, and reads the older kinds too (Triple DES and RC2).
  A file asking for more than ten million rounds of its password is refused, as it would keep the device busy for minutes.
- **A certificate of Android's own stays there**: `KeyChain` shows its own list, the user chooses, and Android lets the app sign with that one.
  The app keeps only the name Android gives it, and forgets it once Android no longer has it or takes it back.
- **A certificate made in the app** is self-signed, with an RSA key of 3072 bits, valid for 5 years, for signing only.
  Every screen says what it is worth: it shows that a document did not change, not who signed it.
- RSA keys under 2048 bits and elliptic curves under 256 are refused, as are curves the device's keystore does not know.
- Deleting a certificate deletes its key, which cannot be undone, so it asks first; taking one of Android's own off the list offers "Undo".
- Names in certificates are text from strangers: control characters and those that turn the text's direction are left out, and their length is limited.

## Consequences

- `:core:signing` holds the store and everything else that uses BouncyCastle; the screens are in `:feature:sign`.
- "Delete all app data" and uninstalling delete the keys with everything else, and a key is never in a backup.
  Losing the device loses the key: the file it came from is its only copy, and one made in the app has none.
- The app now bundles BouncyCastle, which R8 cuts down to the classes it uses.

## Verification

- `Pkcs12FileTest` opens files of every age, with wrong passwords, no password, no key, and with bytes changed throughout.
- `CertificateStoreTest` runs on devices with the real keystore: keys sign and cannot be read, a wrong password keeps nothing.
- `CertificatesScreenTest` drives the screens on a real store.
- `CertificatesEndToEndTest` imports a file through the system's picker, and installs one in Android and uses it from there, on Android 9 and 17.
