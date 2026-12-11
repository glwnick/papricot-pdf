# ADR 0018: Documents open where the reader left them

Status: accepted, 2026-12-03 (Phase 1 item 12).

## Context

Phase 1 item 12 asks that each document reopens at its last page, zoom and layout mode, unless history is off or incognito is on (item 25), and that the place survives process death.
The canvas already describes a place whatever the screen is (`CameraAnchor`, ADR 0009), and saved it with the activity's state; the `recent_documents` table had columns for a place since ADR 0012, which nothing filled, and which lacked what paged flow and layout modes (ADR 0015) added since.

## Decision

- **The place lives in the document's entry on the recent documents** (`RecentDocuments`, ADR 0017): page, offset into it, position across, zoom, and the layout the reader chose (none if they chose none, so the default keeps following the screen).
  So there is one rule instead of several: no entry, no place.
  With history off nothing is recorded and turning it off deletes every place; removing a document or clearing the list forgets its place; incognito (item 25) only has to record nothing.
  A document that needed a password keeps its place too: it is a page number, not content.
- **Database version 2** adds `topY` (the position across in paged flow) and `layout`, with Room's automatic migration from version 1.
  The layout is stored as words ("paged two-pages cover-alone"), which the viewer writes and reads (`LayoutWords`): names keep their meaning when the enums change, and a word from a newer version is left out.
  Recording an open now updates the name and the time only; it used to write the whole entry back, which could have undone a place kept meanwhile.
- **When it is kept**: once the reader has stayed at a place for a second, when the app leaves the screen (`ON_STOP`), and when the document closes; only if it changed.
  So even an app stopped without any warning while reading (a crash, an empty battery) loses a second at most, and a fling writes once, after it ends.
  Writes run in the app's own scope, one after the other, and reading a place waits for them: a document closed and opened again at once opens at the right place, although the viewer that closed it is gone.
- **Opening there**: the place is read while the document opens in the engine, which takes longer, so it costs no time.
  The 64 page sizes read before a document shows (ADR 0009) are now the ones around the place (16 before it), so its first view is exact wherever it is.
  A file that lost pages since opens at its last page.
- **Who knows the place now**: the open document (`ShownDocument.place`) asks the screen showing it, and remembers the last answer when that screen goes.
  Its `PlaceMemory` tells the history, and a new screen of the same document starts there.
  Saved instance state stays, for documents the history does not know: Android stopping the app in the background never loses the place, even with history off.
  "Try again" after the engine stopped returns to the place too.
- **Pages are rendered only with their real size**: this work found that the app crashed when the reader reached a page whose size was still estimated and turned out to be another shape, as the engine refuses to render outside a page.
  That took a document of mixed page shapes with more than 64 pages, and going far into it before its first view was drawn, or Android restoring the app there.
  `PageRenderer` now knows the sizes read so far (`learnSizes`) and renders a planned image only if it was planned with the page's real size; and the sizes are read at once when a page on screen waits for them, rather than after the first view.

## Consequences

- The place is tied to the document's URI: the same file reached through another app may have another URI, and then opens at page 1 the first time.
  Recognizing a file by its content would need reading it, and would remember files the user removed from the list; not worth it.
- Benchmarks open a copy the app has never seen each time (a `copy` parameter in the URI), as they expect page 1.

## Verification

- Storage, on devices: the upgrade from version 1 keeps every column; a place asked for sees the last of 50 kept just before; no place without an entry, after removal, or with history off; recording an open again keeps it.
- JVM: `RememberedPlaceTest` in `:feature:viewer` (reopening, settling, leaving the app, screens that come and go, sizes around the place, lost pages, passwords, trying again), `ReadingPlaceTest` (every layout reads back, stored words keep their meaning), `PageRendererTest` (a page waits for its size and is never rendered in another).
- Devices: `RememberedPlaceDeviceTest` (same spot and zoom to the pixel, same layout), and `DocumentCanvasTest` for a page reached before its size is read, which crashed on both emulators before the fix.
- End to end, `RememberedPlaceTest` in `:e2e`, on the phone and on Android 9: choose "Page by page", go to page 6, stop the app by force while it is in front, start it, open the file from home: page 6 in the same spot; and the same when Android kills the app in the background and the user returns to it.
  With the place not read back, the first fails, so it tests what it says.
- Benchmark: `ReopenBenchmark` opens the 1,000-page document at page 900 (target under 1 s, as for page 1): 92 ms on the phone emulator, 173 ms on Android 9, as long as opening at page 1.
- Open: the full gate has not passed with this change yet; the app froze once on Android 9 in `GoToPageBenchmark`, for a reason not known yet (not seen again in the hunt of 2026-12-10, ADR 0033).
