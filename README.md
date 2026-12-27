# Papricot PDF

[![Papricot PDF - private PDF reader and editor. No ads. No tracking. No internet.](store/feature_graphic.png)](https://play.google.com/store/apps/details?id=eu.gn33.papricot)

A native Android PDF reader and editor that respects you.

- **Collects nothing.** No analytics, no telemetry, no account. The app does not even have permission to use the internet.
- **No ads, no limits.** Every feature is free, with no watermarks, page caps or "Pro" tier.
- **Free and open source** under the GNU AGPL v3.0 or later.

Papricot is on [Google Play](https://play.google.com/store/apps/details?id=eu.gn33.papricot) and at [gn33.eu/papricot](https://gn33.eu/papricot/).

## Features

- **Read:** recent files, continuous, single and two-page layouts, smart zoom, search, text selection, table of contents and links, thumbnails, bookmarks, night and sepia modes, printing, incognito mode, and documents of thousands of pages.
- **Annotate:** pen and highlighter with stylus pressure and palm rejection, text markup, shapes, text boxes, notes with replies, stamps, an annotation list, and undo for every step.
- **Fill in and sign:** forms with their calculations and a list of what is missing; handwritten signatures kept encrypted on the device; digital signatures with a certificate, made and checked.
- **Organize pages:** move, turn, duplicate, delete, insert, extract, merge and split; pictures to PDF and pages to pictures.
- **Whole documents:** write text on pages in embedded fonts, redact so that nothing is left in the file, remove hidden data, compress, protect with AES-256, edit the details, flatten.

Saving writes a checked file into the original or a copy, unsaved edits survive the app stopping, and other PDF readers show the result as Papricot does.
Every PDF is parsed in an isolated process with no access to the app's data.

Next, following [the plan](PLAN.md): scanning and text recognition.

## Building

Requirements: Linux with KVM, JDK 21, Android SDK with NDK r30 and platform 37.2 (`scripts/doctor.sh` checks everything and prints fixes).

```bash
scripts/doctor.sh            # check the environment
./gradlew :app:assembleDebug # debug APK in app/build/outputs/apk/debug/
scripts/check-all.sh         # every quality gate
```

## License

Copyright 2026 The Papricot Authors.
Licensed under the [GNU Affero General Public License v3.0 or later](LICENSE).
