# ADR 0070: Merging

Status: accepted, 2026-12-26.

## Context

People have several PDFs, scans and photos that belong together, and want one document of them.
The parts may be many and large, may need passwords, and come from other apps, which may stop lending them at any time.

## Decision

- **The engine makes a new document of whole ones** (`DocumentEngine.create`, `NewDocument`): `add` takes an open document and a title, `finish` ends the file and checks that it opens with all its pages.
  It writes straight to the file, page by page, with the code that extracts pages (ADR 0067), so only one source is open at a time and memory does not grow with their number.
  A document that fails half way leaves nothing to go on with, as what was written of it stays in the file.
- **What each file brings**: its pages with annotations, links and form fields (fields of the same name are told apart, ADR 0067), its layers, and its table of contents below an entry with the file's name.
  Language and output intents are the first document's.
- **Failing to write is not damage**: `NewDocument` and `extractPages` throw an `IOException` when the file cannot be written, and `DocumentDamagedException` when a source cannot be read, so the app can say which.
- **Pictures become a page like the page beside them**: the last page of the PDF before, else the first of the one after, else the paper of the reader's country.
- **A screen of its own, in `:feature:organize`**, for what makes documents out of files rather than changing the open one.
  It is reached from home's menu and from the share sheet, for several PDFs and pictures shared together; one PDF sent that way simply opens.
- **Files are read as they come**, one after another: named first, then looked into for their pages, asking for passwords one by one.
  What cannot be read, or whose password the reader does not give, is left out and named.
  What a file is comes from its content, not from its name or type.
- **Rows move by their handle**, dragged, or tapped for a menu that says the same in words; taking a file off can be undone.
  The handle has no tooltip, as that takes the drag of a finger that rests on it first.
- **The new file is made in the app's own storage and copied once whole** (`WholeFiles`, shared with extracting and splitting), so stopping or failing leaves nothing, and a file chosen to be written over stays as it was until then.
- **After Android stopped the app** behind its picker, the addresses of the files are still there and passwords are asked for again; if a file was lost, nothing is merged and the reader is told, rather than given a document with a part missing.
- **The new document has no password**, and opens in place of the list.

## Alternatives

- **Inserting files into the open document** does the same for a file or two (ADR 0068), but keeps all of them in memory until it is saved.
- **Merging in the background with a notification**: 5,000 pages take a few seconds, so progress with a way to stop is enough.

## Consequences

- Pictures to PDF and the other tools for files (Phase 4 items 8 to 14) use this screen's parts: `PickedPdf`, `PasswordDialog`, `WholeFiles`, `ListScreen` with a bottom bar.

## Tests

- `NewDocumentContract` on the fake, MuPDF in process and the isolated engine.
- JVM: `MergePlacesTest` (dragging, paper, titles), `WholeFilesTest`.
- Devices: `MergeFilesTest` (order, passwords, what cannot be read, stopping, failing, Android stopping the app), `SentDocumentsTest` (shares, also malformed ones), `PicturePagesTest`.
- `MergeStressTest`: 50 files of 5,000 pages in the real app, stopped once and then merged; the engine stays below 100 MB, and picking the place, merging and opening take about 8 s on the emulators.
- End to end: `MergeFilesEndToEndTest` shares a PDF, a picture and a protected PDF through Android's share sheet; `tools/corpus/check-organized.py` checks the result in Poppler, Ghostscript, PDFium and pdf.js, and its table of contents.
