# ADR 0030: Settings, About, licenses and the crash log

Status: accepted, 2026-12-08 (Phase 1 item 24).

## Context

Phase 1 item 24 asks for settings (appearance, reading defaults, privacy), an About screen (version, source, license, a plain-language privacy statement), a checked list of the licenses of everything built into the app, and a crash log the user can read and share (`PLAN.md` section 4.1).
The app has no network access and no crash reporting SDK, so a crash is only ever known if the user chooses to tell.
The app bundles Maven libraries (resolved by Gradle) and native code: MuPDF and the libraries it compiles in, built from source in `third_party/mupdf`.
ADR 0005 left the license list of what is actually built into the app to this item.

## Decision

### Settings

- **One settings screen** (`:feature:settings`), opened from home's menu, with sections Appearance (theme; colors from the wallpaper on Android 12 and newer), Reading (the reading options of ADR 0029) and Privacy (keep recent files, clear them, crash reports), then About.
  Every change applies at once; one that cannot be saved says so in a snackbar.
  Turning recent files off, or clearing them, asks first when there is a list to lose, and deletes the list before the setting changes.
- **Two new settings fields** (`settings.proto`): `theme` (system, light, dark) and `wallpaper_colors_off`, so the zero values are the shipped defaults (ADR 0012); a theme written by a newer version reads as the system's.
- **The theme** comes from `AppearanceViewModel`, which belongs to the activity; `MainActivity` holds its first frame (an `OnPreDrawListener`) until the appearance is read, so the app never shows a frame in the wrong theme.
  From Android 12, `UiModeManager.setApplicationNightMode` also puts the starting window, dialogs and other windows in the chosen theme, and Android remembers it, so a cold start is dark from its first frame without an extra relaunch (checked in the activity's lifecycle events).
  Only a theme read from the settings goes to Android: applying the shipped one while the settings are still being read would undo the remembered theme and restart the activity twice.
  Before Android 12 only the app knows its theme, so `MainActivity` also gives `enableEdgeToEdge` system bar styles for it (light or dark icons, and the navigation bar's scrim on Android 9), before the first frame is drawn.
  Choosing a theme recreates the activity on Android 12 and newer; the theme sheet stays open across it.
- **The theme sheet** is a bottom sheet with radio rows that applies a choice at once, behind it, and says that pages keep their own colors (reading modes are separate, ADR 0025).
- **View models belong to the activity** (settings, crash reports, appearance), passed to the navigation as functions, as the viewer's are: scoping them to a navigation entry needs `hilt-lifecycle-viewmodel-compose`, a new dependency not worth adding for screens this small.

### About

- Name, tagline, version, and the privacy statement in five short paragraphs: no internet access, nothing collected, what stays on the device (and that none of it goes to cloud backups), crash reports, and what is up to other apps (links, cloud files).
- **Source code** opens `https://github.com/glwnick/papricot-pdf` only through `ExternalLinkDialog`, which moved to `:core:ui` for it, with `ExternalAddress` and their strings (`ui_link_*`); the repository is private until the v0.1 beta (`docs/progress.md`).
- **License** shows the app's own license (`LICENSE`, AGPL-3.0-or-later); **Third-party licenses** lists every component.

### The third-party list

- **`app/third-party.toml`** is the one list: a `[[component]]` table per component with its name, version, SPDX license, website, the notice its license asks to show, its license texts (files in the repository), and what it covers: Maven modules (`maven`), native source folders of MuPDF (`native`), files in the app's sources whose copyright is not the project's (`files`), and native libraries that come prebuilt in AARs (`prebuilt`).
  Texts the vendored code does not carry (protobuf's, the Adobe CMaps') are in `app/licenses/`.
- **`ThirdPartyLicensesTask`** (build-logic) runs for each variant before its assets are merged: it reads the list (a strict TOML subset; anything else fails), checks it against the variant's resolved runtime classpath (every library covered by exactly one entry; an entry naming a library the release build does not bundle fails the release build), and writes the screens' assets under `licenses/`: `index.tsv`, each license text, and `papricot.txt` from `LICENSE`.
  So a new dependency without an entry fails the build.
- **`scripts/check-licenses.py`** (in `check-all.sh`) checks what Gradle cannot see: the DWARF compile units of the release build's unstripped `libmupdf_java.so`, each of which must fall under one entry's `native` folders, or be a source file of the project's own by its copyright header (`growing_realloc.c`, ADR 0056) (420 units; brotli, FreeType, Gumbo, HarfBuzz, jbig2dec, lcms2, libjpeg, MuJS, OpenJPEG, MuPDF itself and its fonts and CMaps); every other native library in the APK, which must be some entry's `prebuilt`; files under `src/main` with a foreign copyright, which must be some entry's `files`; and MuPDF's version against `FZ_VERSION`.
  Unused entries fail too, so the list cannot go stale.
  MuPDF's thirdparty folders that are not linked (cmark-gfm, extract, the hyphenation data) are not listed.
  A binary file, such as a font, cannot name its copyright holder itself: `REUSE.toml` does, and one it says nothing of fails the check.
- **The screens** read the assets off the main thread.
  License texts, written for 80 columns, are reflowed (`LicenseText.blocks`) so they wrap to the screen: a blank line ends a paragraph; line breaks stay after short lines, before list items and around copyright lines; columns stay as preformatted text (monospace, scrolling sideways); rules go and the short paragraphs they underline, or centered ones, become headings; C comment marks go; a quote framed by lines of quote marks gets quotation marks, and "o" list markers bullets.
  License texts are English and stay left to right in right-to-left languages.

### Crash log

- **`CrashLog`** (`:core:storage`) keeps reports as text files in `noBackupFilesDir/crashes`, so they are private to the app and never in a backup; it keeps the 10 newest, each at most 64K characters, and each starts with the app's version, the Android version and device, and the time (`CrashDetails` in `:app`).
- **Uncaught errors** in the main process are written by a handler installed in `PapricotApplication.onCreate`, which then passes the error on to the previous handler, so Android still ends the process as before.
  The isolated engine process installs none: it can write no files.
- **Process ends Android records** (Android 11 and newer, `ApplicationExitInfo`) are added when the crash reports are read: native crashes, the app not responding (with the threads' stacks Android kept), and crashes of the engine process; a marker remembers which were already seen, and stops before one whose report could not be written, so it is offered again.
  The settings look for them too before counting the reports, as the engine's crashes are the likeliest ones.
  Their reports say that the version in them is the one installed when they were written, which may be an update of the one that crashed.
- **The crash reports screen** lists them newest first, with the error's own line (without its package) under each date; one opens to its full text, monospace, with Share and Delete.
  Deleting one or all offers Undo in a snackbar and deletes for good when the snackbar goes, or the screen with it; a configuration change keeps the offer, which the screen shows again.
  Reading and deleting take turns, so a read that started before a deletion cannot bring a report back.
  A report's screen reads the reports itself when nothing has, as when Android brings it back after stopping the app.
- **A report leaves the device only through Share**, which hands its text (no file, no URI permission) to Android's share sheet (`ACTION_SEND` in `ACTION_CHOOSER`), where the user picks the app.

### Tests

- JVM: `SettingsRepositoryTest` (new fields, a newer theme, reset), `SettingsViewModelTest` (state, changes, history off clears first, failures reported), `CrashReportsViewModelTest` (undo, a read racing a deletion), `LicenseTextTest`, `CrashLogTest` (process ends recorded once, and again after a failed write).
- Device: `SettingsScreenTest` and `CrashReportsScreenTest` in `:feature:settings` (every row, the theme sheet, confirmations, undo, and the exact intent Share hands over), `SettingsEndToEndTest` in `:app` (every component's license texts load from the real assets, About leads to the licenses and the source dialog, a theme applies at once, with the system bars' icons, and stays across a restart that starts the activity once; a deletion can still be undone after the screen is made again), and `CrashReportsEndToEndTest` in `:e2e` (a real crash with `am crash` writes a report in `no_backup`, the app holds no internet permission, the report shows in Settings, Share opens the share sheet, and it can be deleted), each on Android 17 and Android 9.
- Gates: the license task and `check-licenses.py` were each seen to fail on a missing entry, an unused entry and a malformed list.

## Consequences

- Adding a dependency now needs an entry in `app/third-party.toml`; the build says which library is missing.
- Upgrading MuPDF needs the list's version and, if it compiles new libraries in, new entries; `check-licenses.py` names the compile units nothing covers.
- The settings screen is where later settings go (privacy controls, item 25).
- A crash the user does not share stays unknown to the project; that is the point.
