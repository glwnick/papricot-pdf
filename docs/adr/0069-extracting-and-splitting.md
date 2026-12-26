# ADR 0069: Extracting and splitting

Status: accepted, 2026-12-26.

## Context

Phase 4 lets people take pages out into a new PDF, and split a document into several.
`extractPages` (ADR 0067) already writes chosen pages as a document of their own, with nothing of the others.
What is missing is choosing the pages and the files, writing into a folder, and saying what happened when that fails half way.

## Decision

- **"Extract" is an action of the organizer's bottom bar**: the pages selected go into one new file, which the reader names and places in Android's own picker.
  The bar has room for five actions, so rotating is one button that turns to the right; three taps turn to the left.
- **"Split into files" is an entry of the menu**, for PDFs, as it is about the whole document.
  Its dialog offers every so many pages, ranges (one file each), and, if the table of contents has entries at the top, one file per chapter.
  Where one entry holds all others, those right below it are the chapters.
- **The names are shown before anything is written**: the document's name with the pages' numbers, or a number and the chapter's title, padded so that files sorted by name are in order.
  They hold no character that a common file system refuses and none that turns the direction of the text around it.
- **A folder is picked with Android's folder picker**, and only while the files are written; the app asks for no lasting access.
- **Nothing that exists is overwritten**: every file is made new through the folder's provider, which gives it another name if that one is taken.
  Only Android's own picker for one file lets the reader choose an existing one, and asks them first; it is written over once its pages are ready, never deleted when that fails, and the open document itself is refused.
- **Files are written one by one**: extracted into the app's own storage, then copied, so a file in the folder is whole or removed again.
  Stopping, a full storage and a damaged page say how many files are there; those already written stay.
- **Pages chosen are kept only while the pages stay the same**: Android may stop the app behind its picker and open the document again without its unsaved changes, and then other pages have those numbers.
- **`PageExport` belongs to the open document**, not to the screen, so turning the phone does not stop it.
  The document itself is never changed by it, and unsaved changes are in the new files, as they are what the reader sees.
- **The new files have no password**, also those of a protected document, as the reader who opened it decides where they go; the dialog, or the message after extracting, says so.

## Alternatives

- **A ZIP file with all parts**: one place to pick and one file to write, but nothing on many phones opens it easily.
- **Opening the extracted file at once**: the reader is in the middle of arranging pages; the file is on the recent documents once they open it.
- **Keeping the password**: the engine would need it again, and it is never kept (`docs/adr/0037-unsaved-edits.md`).

## Consequences

- Merging, pictures to PDF and PDF to pictures (Phase 4 items 7 to 9) use `DocumentFolders` and the same way to say how far they are.

## Tests

- JVM: `SplitPartsTest` (ways, chapters, names).
- Devices: `ForeignPagesTest` (nothing of the other pages is in the file), `ContentDocumentFoldersTest`, `PageExportTest` (what is there after a failure, a stop, a closed document), `SplitDocumentTest`, `OrganizePagesTest`.
- End to end: `SplitDocumentEndToEndTest` splits a document and extracts pages through Android's pickers; `tools/corpus/check-organized.py` checks the files with Poppler and qpdf.
