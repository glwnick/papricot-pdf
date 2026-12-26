# ADR 0064: Changing pages

Status: accepted, 2026-12-26 (Phase 4 task 1).

## Context

Organizing a document means moving, turning, deleting, copying and inserting pages without losing anything else in it.
Read in the vendored MuPDF 1.28.6:

- `PDFDocument.rearrangePages` writes a new catalog with only the pages, outline, layers and named destinations: form fields, page labels, metadata, language and tags are lost.
- `insertPage` and `deletePage` go through the page tree for each page, and leave alone what refers to the page.
- An object written over with `writeObject` is not in the journal, while changes to its keys are, so an undo gives back only the latter.
- MuPDF's save option `garbage` leaves out objects nothing refers to and keeps the numbers of the others at its first level.
- A save in full counts the changes as saved and adds a step to the journal, after which an undo no longer reaches them.

## Decision

- **Page changes are edits as any other** (`DocumentEdit.PagesEdit`: move, turn, delete, duplicate, insert an empty page): one named journal step each, taken back and made again with the rest.
- **`PagesPlan` says what an edit does to the order, for every engine and the viewer alike**, and `EditResult.pages` which page is where now (`PageOrder`), which were turned, and the ids given to what is on a copy.
  `DocumentSession.pageCount` follows; `DocumentInfo.pageCount` stays what the file had when it was opened.
- **The engine changes the page tree itself** (`PageTree`): it is read once, and only the lists that change are written, whatever the number of pages.
  A page takes with it what it had from the nodes above it, and gets explicit defaults for what it would have from its new ones.
- **What leads to a page follows it**: destinations name the page's object, which stays the same; those that count pages are made to name it.
- **What leads to a deleted page goes with it**: links, named destinations, the opening action, outline entries with nothing below them, its form fields shown nowhere else, and its part of the tags.
  An annotation shown on another page too stays.
- **Page labels stay with their place in the document**, as the numbering of a report should not be broken by a page moved in it; pages put in join the range they are put into.
- **A copied page is a page of its own**: annotations and form fields are copied, the content and pictures are shared.
  A copied field gets a new name ("name 2"), so it is filled in by itself; it keeps no calculation, and a copied signature field is not signed.
  Some apps list a widget in its field without naming the field in the widget: it is told first (`FieldParents`), or the copy would belong to none.
  The copy is not in the tags, which would read its text twice.
- **What was on a deleted page is not in the saved file**: the objects of the page and its annotations are emptied, and the save writes the file in full without what nothing refers to.
  A signed document is only ever appended to, as its earlier version is what was signed, so the deleted page can still be found in it.
- A document keeps at least one page, and pages can be changed in documents of up to 100,000 (`DocumentEdit.MAX_PAGES`), so a reply always fits in a binder transaction.
- **After a save in full the document can still be undone**: `write_document.c` keeps MuPDF from journaling the save and counting the changes as saved, and the app no longer appends to that document.
- Unsaved page changes are kept in the edit log (version 11), with the ids of what is on a copy, so later edits of it are made to the right annotation or field when they are made again.

## Consequences

- A written document is checked for the order of its pages too, not only for their number.
- Nobody may hold a page index across an edit without following `EditResult.pages`.
- Deleting pages from a large document makes its next save slower, as it is written in full.

## Tests

`DocumentPagesContract` runs on the fake, MuPDF in process and the isolated engine against `pages.pdf` (`tools/fixtures/make_pages.py`); `PageEditsTest` looks at what is written into the file.
`CorpusPagesTest` makes each kind of change in every corpus file and compares each page's drawing with the original's, after the edits, after an undo and in the saved file, which `tools/corpus/check-pages.py` checks with qpdf and Poppler.

## Alternatives

- `rearrangePages`: loses form fields, labels, metadata and tags.
- Labels that move with their page: a page moved from the introduction would carry its Roman numeral into a chapter.
- Leaving deleted pages in the file, as an append does: the reader would send others what they believe is gone.
