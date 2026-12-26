# ADR 0068: Inserting pages

Status: accepted, 2026-12-26.

## Context

Phase 4 lets people put new pages into a document: a blank one, pages of another PDF, or pictures.
The engine can already insert a blank page (ADR 0064) and the pages of a PDF that `extractPages` wrote (ADR 0067), and the organizer (ADR 0066) is where pages are arranged.
What is missing is choosing, asking, and turning pictures into pages.

## Decision

- **The organizer's bottom bar offers "Blank page", "From a PDF" and "Pictures" while no page is selected**, and what can be done to pages once some are.
  Before, it showed five disabled buttons at that moment, so nothing is lost and nothing needs a menu.
- **One dialog asks where the pages go**, with the same choice as "Move": before or after a page, at first after the page the reader was on.
  A blank page also has a size (that of the page beside it, A4 or Letter, turned as that page is), and a PDF of several pages a field for which of them (`pagesIn`: "1-3, 5", "8-", "3-1"; empty means all).
- **The pages inserted are selected**, said by TalkBack and scrolled to, as they are what is moved, turned or taken back next.
- **`PageInsertion` belongs to the open document**, not to the screen, so turning the phone while a file opens or a password is typed loses nothing.
  The password itself is never kept, not even across a turn of the screen.
- **Pages come through a file of the app's own**: `extractPages` or `PictureWriter` writes it into the folder for saves, `DocumentEdit.InsertPages` reads it, and its name is removed at once.
  `SharedFile` keeps it open for the document (undo and redo) and for the log of unsaved edits.
  Nothing is held in memory twice, and a failure before the edit leaves the document as it was.
- **The reader can give up until the pages are on their way into the document**; from then on it is an edit like any other, and undo takes it back.
- **Pictures become PDF pages without being compressed again where possible** (`PicturePages`): a JPEG's own data goes in as it is, with its color profile and turned as its Exif says; any other picture is decoded and written without loss.
  Each page is as large as the page beside it, turned as the picture is, with the picture as large on it as it can be.
  A picture larger than 16 megapixels that has to be decoded is scaled down to that, as a phone has no memory for more, and to fewer where the app gets less than 192 MB.
- **Pictures and PDFs are picked with Android's document picker**, one PDF or any number of pictures, so no permission is needed.
- **A document's restrictions are not enforced**, as in reading (ADR 0027): one that needs a password asks for it, and one whose author denies copying gives its pages like any other.

## Alternatives

- **A menu with "Insert"**: one more step for something the bar has room for.
- **Dropping a file between two pages of the grid**: no other app on a phone offers files to drag; the pages can be dragged once they are in.
- **Building picture pages in the engine**: pictures would have to be decoded there, with MuPDF's decoders instead of Android's, which read more formats (HEIC, AVIF) and are kept up to date by the system.

## Consequences

- Merging documents and making a PDF of pictures (Phase 4 items 7 and 8) use the same `PicturePages` and page ranges.
- `DocumentTools` is what a shown document needs of the app to change; tests make one with `toolsOf`.

## Tests

- JVM: `PageRangesTest`, `JpegFileTest`, `ImagePdfWriterTest`, `PicturePageTest`.
- Devices: `PicturePagesTest` (every kind of picture, opened again by Android's own PDF renderer), `InsertPagesTest` (each kind, password, damaged and unreadable files, turning the screen, giving up).
- End to end: `InsertPagesEndToEndTest` picks a PDF and pictures through Android's picker and saves; `tools/corpus/check-organized.py` checks the file in other readers.
