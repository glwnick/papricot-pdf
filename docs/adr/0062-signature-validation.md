# 0062. Signature validation

Status: accepted, 2026-12-25

## Context

A signed document is worth its signature only if the reader learns whether it holds.
Phase 3 item 15 asks for a status when a signed document opens and a panel for each signature: who signed, when they say they did, whether what they signed is intact, what changed after, and the certificate.
The app never goes online, so it cannot ask whether a certificate was revoked, and it must never claim more than it checked.

## Decision

### Who does what

- The engine, in its isolated process, reads the file: `DocumentSignatureReading.signatures()` gives each signature's CMS bytes, the bytes it covers, what changed after it and what it says of itself, and `digestOf` digests the covered bytes.
- The app reads the CMS signature and the certificates (`SignatureChecker` in `:core:signing`, with BouncyCastle), because the certificates to trust are in the app: Android's store, the user's own and those the user trusts.
  Whatever a signature holds, reading it gives "can't be checked", never an error: sizes and counts are limited, and every exception of the libraries is caught, a stack overflow from endless nesting included.
- The viewer checks the signatures of a signed document once its first pages are drawn, and again after each save (`DocumentSignatures`).
  The reader is told once, in a notice that opens the panel (`Panel.Signatures`), which the menu opens too.

### What a signature covers

- A signature must cover the file from its start to the end of its version, but for its own contents: the hole in `/ByteRange` must be exactly the hexadecimal string of `/Contents`.
  Anything else could hide changed content, and counts as not valid.

### What changed later

- The engine opens the version that was signed, which is the start of the file, and compares it with the document as it is now (`VersionComparison`), object by object from the catalog on.
- Filling in fields that are not locked, and new signature fields, count as `Forms`; metadata, a document timestamp and the data for long-term validation as `Details`; everything else as `Other`.
- MuPDF's own check (`pdf_validate_signature`) is not used: it compares only the last state of each object, and takes a page that was given a signature field for tampered with, so of two signatures the first would always look broken.

### Trust

- A certificate is trusted if it is the user's own, if the user trusts it or one that vouches for it, or if an authority of Android's vouches for it.
  A certificate the user trusts vouches for others only if it is an authority's, or whoever has the key of one person's certificate could sign in any name.
  Only the authorities that come with Android count, not those a user or an administrator added for websites.
- Paths are checked as RFC 5280 says, by Java's `CertPathValidator`, at the time of the check and without revocation.
  The time in a signature is the signer's word, so an expired certificate is not trusted, whatever the signature says of when it was made.
- A certificate that is only for something else (`extendedKeyUsage`), such as websites or programs, is not trusted to sign documents: anyone with a website gets one from an authority Android trusts.
- A certificate whose key usage excludes signing is not trusted, nor is a signature with SHA-1 or an RSA key under 1,024 bits.
- `TrustedCertificates` keeps the certificates the user trusts as files in storage that is not backed up.
  They are added from the panel, after a dialog that shows the fingerprint to compare, or from a file in the certificates settings, where they are removed too.

### What is said

- The verdicts, from the worst: not valid, can't be checked, changed after signing, not confirmed who signed, valid.
  A document gets the worst of its signatures' verdicts; a timestamp from a service nobody trusts takes nothing from the others.
- A time from the signature is shown as "according to the signer. This isn't proven"; one from a timestamp in it as confirmed only if its service is trusted.
- The panel always ends with what was not checked: whether a certificate was revoked.

## Agreement with pyHanko

- `tools/fixtures/make_validation.py` makes 20 signed documents, each left alone or changed in one way, and writes down what pyHanko says of each; `--check` asks it again.
  `LaterChangesTest` and `SignatureValidationTest` compare the engine and the app with that, and with what pyHanko says of the ten signed corpus files that open.
- `HostileSignaturesTest` (`:core:engine-ipc`) reads signatures made to hurt: byte ranges that overflow, overlap or point outside the file, contents of megabytes or nested without end, many signatures, names and reasons of any length, and fields that refer to each other in a circle.
  `SignatureCheckerTest` damages a good signature at every byte.
  None may stop the app.
- A signed field counts with or without a widget: a signature that shows on no page is checked, and broken by an edit, like any other.
- `SignatureBenchmark` checks the signature of the 1,000-page document, unchanged and changed after it was signed; the target is 500 ms.
- The app is stricter in one case (`written-ahead`): a page refers to an object that is written only after signing, so the page changes though the page object does not.
  pyHanko takes that for a detail, the app for a change.

## Consequences

- Many documents signed with national or company certificates show "not confirmed who signed", as Android trusts few authorities that issue certificates for signing.
  The user can trust the signer's certificate or the authority's.
- Trust lists of the European Union would need a download, which the app cannot make; they could come with the app later, as a file reviewed at each release.
- A new kind of change to a document in the app must be told apart in `VersionComparison` if signers may allow it.
