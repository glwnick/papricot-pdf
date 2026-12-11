# ADR 0031: Privacy controls

Status: accepted, 2026-12-09 (Phase 1 item 25).

## Context

Phase 1 item 25 asks for incognito mode with a calm indicator, an option to hide the app from screenshots and the recents screen (`FLAG_SECURE`), deleting all the app's data, no personalized keyboard learning in password fields, and backup rules that keep everything out of cloud backup (`PLAN.md` section 4.1).
The app already had history off (ADR 0017): the list, places, thumbnails and bookmarks are deleted and nothing is recorded.
The settings already held a `hide_from_screenshots` field that nothing applied, and backup rules that nothing tested.
Compose's text fields have no option for `IME_FLAG_NO_PERSONALIZED_LEARNING`, and do not set it for passwords either.

## Decision

### Incognito

- **A setting of its own** (`incognito` in `settings.proto`), kept across restarts, off by default.
  Incognito is not history off: it keeps the recent files as they are and adds nothing, so a reader can open one file privately without losing the list.
  It stays on until turned off, and a sign in the bars says so the whole time.
- **One history mode** (`HistoryMode`: recording, off, incognito), which `AppModule` derives from the settings, is the only thing `RecentDocuments` asks; history off wins over incognito.
  While incognito, nothing is written: no entry or open time, place, thumbnail or file permission.
  Bookmarks are neither shown nor changed (`StoredBookmarks.Incognito`, `BookmarkChange.Incognito`), and the viewer says "Bookmarks are not kept while incognito"; showing the bookmarks of a listed file while refusing new ones would invite edits that cannot be kept.
  Opening a listed file still reads its place, so it opens where it was left, and does not move it.
  `record` says whether the history keeps the document, so the viewer renders a thumbnail only when it will be stored.
  Settings that cannot be read leave the history as incognito does: nothing is written, and reading goes on.
- **Turned on and off** from home's menu, next to "Keep recent files", and in Settings, under Privacy; turning it on deletes nothing, so it asks nothing.
- **The indicator** (`IncognitoIndicator`, `:core:ui`) is an icon button in the top bars of home and the viewer, in the bar's own color: calm, but always there while incognito is on.
  Its dialog says what incognito does and offers "Turn off".
  The icon (a hat over glasses) is drawn for the project in the weight of the Material Symbols around it.
  The activity provides `LocalIncognito`, so feature modules read it without depending on the settings.

### The keyboard

- **`PrivateKeyboard`** (`:core:ui`) adds `IME_FLAG_NO_PERSONALIZED_LEARNING` to what every text field inside it tells the keyboard, through Compose's `InterceptPlatformTextInput`, which also reaches dialogs.
  The password prompt is always inside one; the whole app is inside one while incognito, so search, "Go to page" and bookmark names are covered too.
  The flag is a request that keyboards honor by choice, so the app's words say the keyboard "is asked" not to learn.

### Hiding from screenshots

- **`FLAG_SECURE` on the activity's window**, applied by `MainActivity` from `PrivacyViewModel` before the first frame, as the theme is; Compose's dialogs and menus inherit it (`SecureFlagPolicy.Inherit`).
  It covers the whole app, not only open documents: the file names on home are private too, and one rule is easier to trust.
  The first frame waits for the privacy settings with the appearance, so a hidden app is never drawn unhidden.
  Screenshots then come out black on Android 10 and newer, and are refused on Android 9.

### Deleting all data

- **`ActivityManager.clearApplicationUserData()`**, after a confirmation that says the app will close.
  Android deletes everything the app keeps (files, databases, settings, caches, crash reports) and the file permissions it holds, then ends its processes; nothing the app could miss, unlike deleting its folders one by one while its own objects hold some of them open.
  The app starts again as just installed.

### Backups

- The backup rules exclude every domain, device-protected storage included, on Android 9 to 11 (which cannot tell cloud backup from a transfer) and from cloud backup on Android 12 and newer; a transfer to a new device carries only the settings file.
  `BackupRulesTest` parses both files and the manifest that names them.

## Consequences

- Incognito, history off and the keyboard flag are each one switch with one path through the code: `HistoryMode` for what is written, `PrivateKeyboard` for what keyboards are told.
- A user who forgets incognito is on sees the sign on every screen with a document or the list.
- "Delete all app data" cannot be undone and closes the app; its confirmation says both.
- Tests: `PrivacyEndToEndTest` (incognito from home leaves no row and no file behind after reading and bookmarking; screenshots are blank while hidden), `DeleteAllDataEndToEndTest` in `:e2e` (no file and no permission left, the app as just installed), `PrivateKeyboardTest`, `RecentDocumentsTest.incognitoAddsNothingAndChangesNothingKept`, `BackupRulesTest`, and screen and view model tests for each control.
