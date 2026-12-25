<!--
SPDX-FileCopyrightText: 2026 The Papricot Authors
SPDX-License-Identifier: AGPL-3.0-or-later
-->

# 0059. Signing documents digitally

- Status: accepted
- Date: 2026-12-25

## Context

A digital signature proves who signed a document and that it did not change since.
The app has to make the kind European rules and Adobe Acrobat accept today: a PAdES baseline B-B signature (ETSI EN 319 142-1).
MuPDF can fill in a signature field, leave room for the signature in the file and say which bytes it covers, but makes no signatures itself.
The document is hostile input read in an isolated process (ADR 0004), and the key that signs is the most valuable thing a user can give the app.

## Decision

### Who does what

- `DocumentSigning.sign` in the engine API writes the document with its edits and one new signature into an empty private file.
- The engine never sees a key.
  It calls the `DocumentSigner` the app gave it, across binder, with the SHA-256 digest of the bytes the signature covers, and gets the signature back.
  The app's side answers once per signing, and what the key's owner throws (a locked key, a removed one) stays in the app and comes back to the caller as it was.
- `PadesSigner`, in the new module `:core:signing`, makes the signature with BouncyCastle: a detached CMS one with SHA-256, for RSA keys of 2048 bits or more and elliptic curve keys of 256 bits or more.
  It holds the certificate chain, and among what is signed, the digest of the signing certificate, as B-B asks.
  The time is left out of it, as PAdES forbids it there: the document states it, and nothing proves it without a timestamp service, which needs a network.
- The key signs through Android's own `Signature` class, so one in the system's keystore or KeyChain never leaves it, and BouncyCastle is not registered as a security provider.

### The open document stays as it is

- Signing never touches the session's document.
  The engine writes it into the target file as a save does (ADR 0036), opens that file as a document of its own, signs there, and appends the result to the same file.
  Whatever fails or is refused leaves the session, its unsaved edits and its undo steps as they were, and a document can be signed into a copy without saving it first.
- The signature is always an incremental update: the bytes before it are never written again, so earlier signatures stay valid.
  A file that cannot be appended to (one that needed repair, or with bytes before its header) is written in full once, before it is signed.
- MuPDF copies a document before what it appends to it.
  Here both are the same file, so the stream it writes through leaves out what falls on the bytes already there.
- Afterwards the engine opens the file again and checks it as after any save, and also that the signature it holds is the one made, that it covers everything but itself, and that the digest of what it covers is the one that was signed.
- MuPDF writes the places of a signature's bytes as 32-bit numbers, so a file that would pass 2 GB is refused.

### What MuPDF leaves to correct

- It counts a field as signed the moment it fills its value in, and whatever changes after that goes into another version of the file, behind the one the signature covers.
  So everything the app adds has to be there by then: the engine leaves it in the field under a key of its own, and `signature_extras.c`, linked into MuPDF's library with `--wrap`, moves it into place at MuPDF's last step before that moment.
- It writes the older `adbe.pkcs7.detached`; the value becomes `ETSI.CAdES.detached`, with the signer's name, reason and place.
- A field it creates locks every other field once signed, so nobody could fill in or sign the document after: that lock is taken out.
  A field of the form's own keeps the lock its author gave it.
- It writes the value into the widget; where a field has several, the field gets it too, as other apps look there.
- Its own look is in English, with its logo: `DigitalSignatureLook` draws a picture, such as a handwritten signature, and the lines the app gives, in any script.
  A field without an area is signed out of sight.
  MuPDF cuts laid out text to a box it does not move along with the text, so moved text goes through a display list of its own.

### Certified documents

- The author of a document can certify it with a signature that says what may change after it (`DocMDP`): nothing, its form, or its form and its annotations.
  None of them allows a new signature field, and pyHanko calls the certification broken by one, so a certified document is signed only in its own empty fields, and not at all where nothing may change.
- `DocumentInfo.certification` says so when the document opens, and `DocumentInfo.signedCount` how many of its signature fields are signed: only those can break, so a form whose signature fields are all empty no longer asks before it is edited (ADR 0036).

### The form before its first signature

- A form that asks apps to draw its fields has them drawn into the file first (ADR 0055), as each app would otherwise change them after the signature.
- Its XFA version goes (ADR 0054), as apps that read it would look for the signature there in vain, unless it is all there is to show.
- Neither happens in a document already signed.

## Consequences

- BouncyCastle (MIT) is a new dependency of the app's own process, used for signatures only.
- pyHanko and its dependencies join the tools in `~/papricot-interop`, each checked against its sha256 in `tools/interop/pyhanko.json`; they are for tests and are never in the app.
- Trust, revocation and timestamps are not part of signing: what a reader says about a signature depends on whether it trusts the certificate.

## Verification

- `DocumentSigningContract` runs on the fake, MuPDF in process and the isolated engine: fields and new fields, a second and a third signature that leave the first's bytes as they were, unsaved edits, encrypted and repaired documents, places that cannot be signed, signers that fail, and a certified form (`certified-form.pdf`).
- `DigitalSignatureLookTest` finds every letter inside fields of six shapes.
- `PadesSignerTest` reads the signatures back.
- `SignedFilesTest` signs the fixtures in every way, every corpus form with an empty signature field and a sample of the other files, with test certificates of `tools/fixtures/make_certificates.py`.
  `tools/interop/check-signed.py` has `pdfsig` and pyHanko validate each: intact, by the right signer, trusted under the tests' root, passing the PAdES baseline check, and with earlier signatures as valid as before.
  It also has Poppler, Ghostscript, PDFium and pdf.js draw each signed file (`roundtrip.py --signed`): the page must look as before everywhere but in the signature.
- `SignatureBenchmark` signs the 1,000-page document; the target is 500 ms (`PLAN.md`, section 7).
  It first proves on files it signs itself that it rejects a changed document, another signer, the older kind of signature, an expired certificate and bytes after the signature.
