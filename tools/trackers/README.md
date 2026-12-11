# Tracker signatures

`exodus-trackers.json` is the tracker list published by Exodus Privacy, used by `scripts/check-trackers.py` to make sure no APK we build contains tracking code.

- Source: https://reports.exodus-privacy.eu.org/api/trackers
- Downloaded: 2026-11-27.
- SHA-256: `bf6922f7c95ceb130fcfabf96c32c615e60d62ca507a4b82dcd74b41061c5121`
- Contents: 432 trackers, 428 of them with a code signature (a regular expression over dotted class names).
- License: the Exodus Privacy database is reported to be available under the Open Database License 1.0, with its contents under the Database Contents License 1.0.
  That statement comes from a third-party project's license file; Exodus Privacy's own statement has not been confirmed yet.
  The file is build tooling only and is never shipped in the app.

The scan runs offline against this copy, so builds never contact Exodus Privacy.

## Updating

1. Download the list again from the source above (it is about 570 KB) and replace the file.
2. Update the date, checksum and counts in this README.
3. Run `python3 -I scripts/check-trackers.py --self-test` and `scripts/check-all.sh`.

## How the scan works

Every class defined in the APK's dex files is matched against each signature, as Exodus does.
Release builds are shrunk and renamed by R8, so the debug APK, which keeps every dependency's real class names, is the meaningful one to scan; both are scanned.
`--self-test` compiles a class in the `com.appsflyer` package, converts it with `d8` and confirms the scan reports it, so the check can never pass only because it found nothing.
