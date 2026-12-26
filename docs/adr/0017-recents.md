# ADR 0017: Home with recent files

Status: accepted, 2026-11-30 (Phase 1 item 11).

## Context

Phase 1 item 11 asks for recent documents on the home screen: thumbnails, favorites, search among recents, removing one, clearing all, and "Open file"; the app keeps read access to recent files (persistable URI permissions) and says so when a file has gone; history can be turned off.
It must show home within the cold start target (under 500 ms) with 200 recents, thumbnails come from a size-capped cache in app-private storage, and an end-to-end test reopens a file from recents after the app was killed.
The database (`recent_documents`, ADR 0012) and the `history_off` setting existed already; the home screen only had the "Open PDF" button.

## Decision

- **`RecentDocuments`** in `:core:storage` is the one place recents change: it records an open (name, time; keeping the favorite flag and the position item 12 stores), toggles favorites, removes one, clears all, and keeps at most 200 (the oldest that are not favorites go first).
  Since ADR 0026 an entry also holds its document's bookmarks, which go with it, and a bookmarked document is kept like a favorite; favorites and bookmarked documents together stop at 500 entries, under the 512 permissions Android 11 and later keep, and the document just opened always stays (before, a list of 200 favorites took it off at once).
  It takes Android's persistable read permission for every file it records, where the file's provider grants one (files from the system picker always do; a file another app sends may not), and gives it back when an entry is removed, so the app holds access only to files on its list.
  Android keeps at most 128 such permissions on Android 9 and 10 (512 later) and drops the oldest itself; such a file then counts as gone.
  With history off it records nothing, and turning history off deletes the list, its thumbnails and its permissions (a confirmation dialog says so, when there is a list to lose).
  The viewer sees it only as `DocumentHistory` (record, store a thumbnail, the thumbnail size), so its tests use a fake; `DocumentHistory.None` remembers nothing.
- **Thumbnails**: once a document's first view is drawn, the viewer renders page 1 through the same engine session so that its longer side fits home's 56 dp square at the screen's density, and stores it as a JPEG file in the app's cache directory (JPEG rather than WebP: Android's lossy WebP format constant needs Android 11, and the older one is deprecated), named after a hash of the document's URI (never its name).
  The cache is capped at 16 MB, the least recently used files go first, a file that cannot be written (full storage) leaves nothing behind, and Android may also clear the cache, after which thumbnails come back as documents are opened.
  A document that needed a password gets no thumbnail: its content stays out of storage, as its password does.
  Home decodes thumbnails off the main thread as hardware bitmaps, keeps the decoded ones for the process (keyed by URI and time opened, so a newer thumbnail replaces an older one), and shows blank paper of a portrait page until one arrives (docs/design.md section 7), with a hairline around the image rather than over it.
- **Home** with recents: a top bar with the app's name and a menu ("Keep recent files" with its switch, "Clear recent files"), a search field over the list (a filled pill, Material's search bar look; it filters by name as the user types and says when nothing matches), favorites first under their own heading, then the rest by last opened (headings only when there are favorites); each row shows the thumbnail, the name (two lines at most), when it was opened ("Just now", "5 minutes ago", a date) and a menu button ("Add to favorites" or "Remove from favorites", "Remove from recents").
  Removing one takes it off the list at once with "Undo" in a snackbar; it is removed for good (its permission and thumbnail too) when the snackbar goes, when another message replaces it, or when the user leaves home (docs/design.md section 7: undo where possible).
  A document opened again before that is back on the list, and stays: a removal holds only for the open it was asked after.
  Getting on the list and off it happen one at a time, with the permission and the thumbnail.
  A change that cannot be stored (a full storage) is said in a snackbar; opening and reading go on without the history.
  Clearing all asks first, since it cannot be undone.
  "Open PDF" is a floating action button without elevation (no shadow program on the first frame, ADR 0010); the list keeps room for it at its end and scrolls under the navigation bar.
  Without recents (or with history off), home stays as it was: the app's name, its promise and "Open PDF", with the menu so history can be turned back on.
  New icons are not needed: favorites have a heading rather than a star, and every action is text in a menu.
- **A file that has gone**: tapping a recent first checks that it can still be read (a provider query, off the main thread); if not, home says "“name” is no longer available" in a snackbar with "Remove", instead of opening a viewer that fails.
  Since ADR 0063, a file the app may no longer read is told apart from one that has gone.
- **Recording** happens in the viewer's ViewModel once the first view is drawn, for documents opened by their URI (picked in the system picker, tapped on home, or sent by another app), with the name the provider gives; not for a file that failed or a password the user gave up on.
- **Startup**: home reads the list and the settings on the IO dispatcher, started in `MainActivity.onCreate` when no document was sent, so they are usually ready by the first frame, and home reports itself fully drawn once they are.
  Two first-frame costs turned up and were removed: `BitmapIcon` made the menu icon's hardware bitmap on the main thread (7 to 12 ms on the phone emulator), so icons not rendered yet are now rendered on a background thread and appear a frame later; and the release build crashed reading the settings, because R8 renamed the fields protobuf lite finds by name (`build-logic/r8/protobuf-lite.pro`, applied by the protobuf convention plugin; until now nothing read the settings at startup).
- **Measuring**: a benchmark-only activity in the app's `benchmark` build type (`src/benchmark`, never in the release build), `SeedRecentsActivity`, replaces the recents with N made-up ones with thumbnails; it seeds to the end even if Android destroys it (it empties the list first), and leaves no trace in the task, so Android never creates it again by itself (it once did, and emptied the list).
  `StartupBenchmark.coldStart` seeds none and `coldStartWith200Recents` seeds 200, both gated at 500 ms.
- **End to end**: the test that stops the app has to drive it from outside its process, so it lives in a new module, `:e2e` (a `com.android.test` module against the debug app, self-instrumenting, convention plugin `papricot.android.e2e`): it clears the app, puts `smoke.pdf` in Downloads, opens it through the system picker, goes back, force-stops the app, starts it again, taps the recent and checks page 1's pixels.
  It runs with the other instrumented tests (`connectedDebugAndroidTest`), after the app's own (which run in the app's process and would stop with it), and `check-all.sh` checks its result files too.
  The app's own instrumented tests start from an empty history (`FreshInstallRule`), and the Downloads file and the system picker helpers moved to `:core:testing` (`device` package) for both.

## Plan of work

Status, 2026-11-30: done.

1. `RecentDocuments` (record, favorite, remove, clear, cap, permissions) and `ThumbnailStore` (JPEG files, 16 MB cap) in `:core:storage`, with device tests (Room in memory, real files).
2. `HomeViewModel` and the home screen with recents, search, favorites, row menus, clear, history switch and its dialog, missing files; JVM tests with fakes, UI tests.
3. Recording and thumbnails from the viewer; history off respected.
4. `:e2e` module and the reopen-after-kill test; the benchmark seeding activity and a cold start benchmark with 200 recents.
5. Screenshots (phone, tablet, Android 9, dark, right to left, 200% font), docs, one full gate.

## Verification

- Storage, on devices: `RecentDocumentsTest` (recording keeps favorites and positions, the cap spares favorites, removing and clearing give back permissions and thumbnails, history off records nothing, the thumbnail store keeps within its size).
- JVM: `HomeViewModelTest` (order, search ignoring case and spaces, a search without matches is not an empty history, open or missing, favorites, removal with undo and for good, clear, history off), `OpenHistoryTest` (the open, then a thumbnail fitted to the size; none for a document that needed a password or whose first page is damaged), and the viewer's tests record nothing for documents not opened by their URI.
- Devices: `HomeScreenTest` (8: welcome, headings, search, row menus, both confirmations, the switch both ways), `OpenHistoryDeviceTest` (a real JPEG of page 1 of the right size; none after a password), the app's picker test now expects the file on home, and `ReopenRecentTest` in `:e2e` on the phone and on Android 9.
  With the permission no longer taken, `ReopenRecentTest` fails where it reopens the file after the restart, so it tests what it says.
- Benchmarks (gate run of 2026-12-03), against the 500 ms target: on the phone emulator, cold start takes 105 ms without recents (baseline 102 ms) and 112 ms with 200; before the two first-frame fixes they were 145 ms and 170 ms.
  On Android 9 it takes 245 ms without recents (baseline 221 ms, so 11% slower, within the tolerance: home now has a top bar and waits for the list and the settings) and 320 ms with 200.
- Screenshots: phone light, dark, right to left and 200% font, tablet, Android 9 light and dark; the menus, a removal's snackbar and a missing file's.
