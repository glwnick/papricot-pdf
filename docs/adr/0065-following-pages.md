# ADR 0065: Following pages that move

Status: accepted, 2026-12-26 (Phase 4 task 2).

## Context

The viewer keeps much by a page's number: images, sizes, text, links, notes, fields, search matches, the place on screen, the way back, the selection, drafts being typed, bookmarks and the remembered place.
Once edits move, delete and add pages (`docs/adr/0064-page-changes.md`), a number stands for another page than before, while renders and reads asked for earlier are still on their way.
Opening the document again after each change would lose undo and flash the screen.

## Decision

- **`PageIds` says which page is which**: each page has an id for as long as the document is open, wherever it goes, and also comes back with it after an undo.
  It also knows the page's number in the reader's file, and what to show in place of a page that is gone: the next one, else the one before.
- **Everything is told at once** (`ShowsChanges.pagesMoved`), on the main thread and before anything is drawn or a tap is taken: the sizes, the renderer, the previews, the bookmarks, then the document and what is on screen (`FollowPages`).
- **What is expensive or the reader's own moves; the rest is read again.**
  Images, sizes, the place, the way back, the selected annotation, the open note, drafts and the open field go with their page.
  Only the images of a turned page are let go of: until 2027-01-01 the upright one stayed, at a larger zoom than the new one and so drawn over it.
  Text, links, notes, fields and lists start anew (`DocumentContents`), and a search looks again from its current match without moving the reader.
- **What is read while pages move is never taken for another page's** (`SettledSession`, through which everything reads the document's pages).
  A read starts once no edit that may move pages is on its way and ends the same way; if pages moved meanwhile it fails as for a damaged page, and whoever asked, told of the move by then, asks again.
- **What stands on a page may ask for its place once more after the page is gone**, as Compose lets go of it only with the next composition.
  `PageGeometry.of` and `pointScale` answer for such a page as for one not laid out yet; until 2026-12-27 they ended the app when a page with links on it was deleted while on screen.
- **An edit that waited goes to the page it was meant for** (`DocumentEdit.following`), and is not made if that is gone.
  A change of the pages themselves that waited for another is not made, as it was chosen looking at other pages.
- **The canvas keeps its view** when the pages on screen moved as one; else the reader's page is shown from its top where it went.
- **The history keeps places and bookmarks by the pages of the reader's file.**
  Until a save, they are written by the numbers the file has, so leaving without saving finds them right; a save that moved pages writes all bookmarks anew in one transaction (`DocumentHistory.setBookmarks`).
  A bookmark on a page the file does not have yet is kept in memory until then.
- **What the screen saves across a recreation is restored only if no page moved since** (`whilePagesStay`): the document outlives the activity, and nothing tells saved state where pages went.
- **A signed document asks before its pages change**, even when it is only appended to, as readers count that as breaking its signatures; a certified one refuses, as no certification allows it.

## Consequences

- Nothing in the viewer may keep a page number across a suspension without following it: read `ShownDocument.contents` when it is needed, and keep new state through `FollowPages` or by id.
- `DocumentInfo.pageCount` is what the file had when it was opened; `DocumentSession.pageCount` and `ShownDocument.pageCount` are what there is now.

## Tests

`PageIdsTest`, `QueuedEditsTest`, `SettledSessionTest` and the tests of each holder run on the JVM.
`FollowingPagesTest` gives every page a color and mixes edits, page changes, undo and redo on a device, and looks at a turned page; `UnsavedEditsTest` restores page changes between other edits.

## Alternatives

- Keeping everything by id: every canvas, planner and engine call works with numbers, and would translate each time.
- Opening the changed document again: slow, loses undo, and flashes.
