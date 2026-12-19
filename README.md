# Papricot PDF

[![Papricot PDF - the private PDF reader. No ads. No tracking. No internet.](store/feature_graphic.png)](https://play.google.com/store/apps/details?id=eu.gn33.papricot)

A native Android PDF reader and editor that respects you.

- **Collects nothing.** No analytics, no telemetry, no account. The app does not even have permission to use the internet.
- **No ads, no limits.** Every feature is free, with no watermarks, page caps or "Pro" tier.
- **Free and open source** under the GNU AGPL v3.0 or later.

Papricot is on [Google Play](https://play.google.com/store/apps/details?id=eu.gn33.papricot) and at [gn33.eu/papricot](https://gn33.eu/papricot/).

## Features

Version 0.1 is a fast, private reader: recent files, continuous and page-by-page layouts, smart zoom, search, text selection, table of contents and links, thumbnails, bookmarks, night and sepia reading modes, printing, incognito mode, and documents of thousands of pages.
Every PDF is parsed in an isolated process with no access to the app's data.

Next, following [the plan](PLAN.md): annotations (highlight, ink with stylus, shapes, notes), forms, handwritten and digital signatures, page organization (merge, split, reorder, rotate), compression, encryption, true redaction, scanning and OCR.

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
