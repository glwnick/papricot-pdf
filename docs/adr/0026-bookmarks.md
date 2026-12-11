# ADR 0026: Bookmarks

Status: accepted, 2026-12-07 (Phase 1 item 20).

## Context

Phase 1 item 20 asks that readers bookmark pages in the app, with an optional name, list them and jump to them in a panel, kept per document in the database.
Writing them into the PDF's outline waits for the save pipeline (Phase 2).
The app already keeps one thing per document, its place (ADR 0018), in the document's entry on the recent files (ADR 0017), and the reader can turn that history off, remove an entry or clear the list.

## Decision

### Where bookmarks live

- **A bookmark belongs to its document's entry on the recent files**, like the place: a `bookmarks` table (database version 3, Room's automatic migration) whose rows point to `recent_documents` with a foreign key that deletes them with their entry.
  One rule again, no entry, no bookmarks: removing a document from the list, clearing the list or turning history off deletes them, and with history off nothing is kept.
  Room turns SQLite's foreign keys on for a database that declares one (its generated `onOpen`), which `DatabaseTest` checks.
- **A bookmarked document stays on the list** like a favorite: the 200 entries the list keeps never drop it, so a bookmark is not lost without the reader asking.
  Favorites and bookmarked documents together stop at 500 entries, under the 512 file permissions Android 11 and later keep: beyond that the least recently opened go, whatever they hold, as Android would otherwise drop their permissions itself and leave entries that no longer open (on Android 9 and 10, which keep 128, it does so earlier, as ADR 0017 accepts).
  The document just opened always stays, so a list full of favorites and bookmarked documents still takes a new one.
- **The dialogs that clear the list and turn history off say that bookmarks go too.**
- **A page has one bookmark at most** (the table's key is the document and the page); a name is optional, trimmed, and at most 200 characters, and an empty one means none.
- **The document is the URI**, as for the place: the same file reached through another app is another document.
  Recognizing a file by its content would need reading it and would keep data on files the reader removed; bookmarks written into the file itself (Phase 2) travel with it.
- **The history's interface (`DocumentHistory`) gained the bookmarks**: a flow of a document's bookmarks (`StoredBookmarks`: kept, not kept, or unreadable when the database cannot be read), and adding, renaming and removing, each answering done, not kept (history off), not saved (the storage is full) or unchanged (the page already has a bookmark, or no longer has one, as after a change in another window).
  Its defaults keep no bookmarks, so fakes that do not care need nothing.
  `RecentDocuments` changes bookmarks under the same lock as entries come and go, so a bookmark never outlives its entry; it now takes the history's tables (`HistoryTables`, which the database implements) instead of one DAO.

### In the viewer

- **`DocumentBookmarks` follows the document's bookmarks** from the database while it is open, and makes changes in the ViewModel's scope, so a change asked for just before leaving is still made.
  Changes are made one at a time and show at once, before the database reports them, and the bar's button waits until the bookmarks are first read: a quick second tap undoes the first, and a tap as the document opens acts on its real bookmarks.
  It sits beside the document in `ViewerUiState.Showing`, not inside it: the file does not contain them.
- **The top bar has a bookmark button** between search and the menu: an outlined ribbon for a page without a bookmark ("Bookmark this page"), a filled one for a page with one ("Remove bookmark"), for the page the bar names.
  Ctrl+D does the same, as in browsers.
- **Bookmarking says so and offers to name it** ("Page 5 bookmarked", "Name it"), so the common case is one tap and a name is one more; removing from the bar offers "Undo", which brings the bookmark back with its name and date.
  With history off, the reader is told that bookmarks are kept with the recent files, which are turned off; when the database cannot be read, that bookmarks cannot be read now; renaming a bookmark removed meanwhile says the page no longer has one.
- **"Bookmarks" in the menu opens a panel** in the same places as the table of contents and the thumbnails (ADR 0020, ADR 0021): bookmarks by page, each with its name, or else the page as the bar names it ("Page 5 of 12", "Cover (1 of 7)"); a named one shows its page label at the end, like a section in the table of contents.
  The bookmark on a page on screen is marked like the current section; a tap goes to the page; each row's menu renames or removes it.
- **Removing in the panel leaves a row with "Undo" in its place** until the panel closes, since a message would be hidden behind the panel's sheet on phones.
- **Bookmarks beyond the end of a file that lost pages are kept but not listed**, for when the file comes back.
- **The naming dialog waits for the bookmarks** when the app comes back after Android ended it, so it starts from the bookmark's name.
- **A name is cut between characters**, never inside a pair of UTF-16 units, in the field and in the database.

## Alternatives considered

- **Bookmarks independent of the recent files**, kept with history off and after an entry is removed: they would keep a record of documents the reader asked the app to forget, against the promise of the history switch; and the app would hold data for files it no longer has access to.
- **A content fingerprint as the document's identity** (the PDF's `/ID`, or a hash): needs reading or hashing the file on every open, and IDs are copied between unrelated files by some tools; not worth it while bookmarks can be written into the file in Phase 2.
- **A dialog to name every new bookmark**: most bookmarks need no name, and a dialog would make the most common action two steps.
- **A message with "Undo" for removals in the panel**: hidden behind the bottom sheet on phones.
- **Merging the bookmark queries into the recent documents' DAO**: one interface of fifteen functions; two DAOs behind one `HistoryTables` keep each small.

## Consequences

- Turning history off, clearing the list or removing a document deletes its bookmarks, as the dialogs say; removing a single entry says nothing more than before, but can be undone while its message shows.
- With history off, the bookmark button stays, and explains why nothing is kept, rather than vanishing.
- Bookmarks do not leave the device or the app until Phase 2 writes them into files the reader saves.

## Verification

- Storage, on devices (`BookmarksTest`, `DatabaseTest` in `:core:storage`): listed by page with names and times; one per page; names trimmed and cut between characters; renaming and removing, and unchanged for a bookmark that is gone; a removed bookmark comes back as it was; none for a document the history does not keep or with history off; they go when the entry is removed or the list cleared; a bookmarked document stays on a full list, within the limit of 500; the list follows changes; a full storage is reported, never a crash, and a database that cannot be read is reported as such; the upgrade from version 2 and the foreign key.
- JVM (`DocumentBookmarksTest`): read, then following the history, also when history is turned off elsewhere; a document without an address has none; a removed bookmark comes back with its name and time; a change is made even if the screen that asked is gone (fails when the change runs in the caller's scope); a toggle waits until the bookmarks are read (fails without the wait); a second toggle undoes the first before the database reports it (fails when changes wait for the database to show); an unreadable database is not taken for history off; closed, it stops following.
- UI, on devices (`BookmarksTest` in `:feature:viewer`, with the real history on an in-memory database): the bar bookmarks the page and the message names it; the bar removes it and "Undo" brings it back; the panel lists by page and goes to the one chosen; the panel renames and removes with a way back; the panel without bookmarks says how to make one; with history off the reader is told; Ctrl+D both ways; restored after Android ended the app, the naming dialog waits for the bookmarks and starts from the name.
  Writing it found that a bookmark removed in the panel and its "Undo" row briefly had the same key in the list, which stops the app.
- End to end (`BookmarksEndToEndTest` in `:app`): a bookmark made after picking a file is there when it opens again from the recent files, and gone after the entry is removed.
- Screenshots reviewed: the bar, the message, the naming dialog, the panel with named, unnamed and current bookmarks, the "Undo" row, the empty panel and history off; light and dark, right to left, 200% text, tablet with the panel beside the document, and Android 9.
