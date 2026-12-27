# ADR 0079: Text on pages

Status: accepted, 2026-12-27.

## Context

A text box (ADR 0042) is an annotation: every reader lets people move or delete it, and some do not print it.
People who add a line to a letter or a price list want it to be part of the page, in a font that suits the page.
But once text is page content there is nothing left that says which letters belong together, so it cannot be taken hold of again.

## Decision

### Edit mode

Edit is a mode of its own beside Annotate, Fill and Organize, for what the pages themselves show, with two tools: one that writes text and one that takes hold of text written before.
Text is typed as text boxes are, over the page and in the app's own field, so typing shows within one frame.
Its style is the font, bold, italic, the size, the color and the alignment, kept in the settings like any tool's.

### An annotation until the save, page content after it

- **Until the document is saved** the text is a stamp annotation with an appearance, marked with an entry of the app's own (`/PapricotText`) that holds how it was written.
  So moving, changing, deleting, undo and the kept unsaved edits (ADR 0037) are those of every annotation, and the app shows it as `AnnotationKind.PageText`.
- **Whenever the document is written** - saved, protected, or its pages copied into another file - the text is made part of its page the way flattening does it (ADR 0046).
  This happens in the engine, in an operation that is given up afterwards, so a save that fails leaves everything as it was, and a copy leaves the open document's text movable.
  Printing a changed document draws its pages, text included.
- **After a save** the engine reads the written file (ADR 0036), where the text is page content; `SaveReport.settled` names those pages, and the app says once that the text is now part of the page.
- The other modes leave the text alone: annotate mode's select tool does not take it, and the list of annotations does not show it.
- Text that cannot be made part of its page, as on a page whose content is broken, is written as the stamp it is rather than lost.
- In a signed document the text counts as a change of the pages, so it is asked about and refused as those are (ADR 0065).

### A journal set aside

MuPDF drops the steps that can be made again at the first change of any operation, also one that is given up.
`own_journal.c` therefore gives the document a journal of its own for the time of writing, and puts its own back after it.

### Fonts

- Text is written in one of the app's fonts or one the reader added (ADR 0078), laid out by MuPDF's HTML engine with that font as the only `@font-face`.
  Letters the font lacks come from Android's fonts, and only the letters used go into the file.
- The app tells the engine a font the reader added once per document, before the edit that needs it (`addFont`).
  A font removed since is replaced by Noto Sans.
- While typing, the app draws its own fonts from the same files the engine uses, so nothing moves when the text is done.
  It never opens a font the reader added, as only the isolated engine does that; the text stands in Noto Sans meanwhile and a hint says so.
- Lines are 1.4 times the size apart, which is as high as the app's fonts are.

### Where the text stands

The tap is where the first line starts, ends or has its middle, as the alignment says, and choosing another alignment turns the text around that point.
The box is as wide as its text, up to the edge of the page.
Changing the words or the style later gives the text room to grow the same way; text whose lines were broken keeps the width of its box.

## What was considered

- **Page content at once**: moving it would mean finding and rewriting it in the content stream, and undo would have to undo that.
- **Keeping it an annotation for good**: that is the text box, which exists.
- **Keeping the mark in the file, so that text can be changed after a save**: other programs change the content without knowing of the mark, and the two would then disagree.
- **Changing text that was there before**: PDF has no paragraphs, and fonts in files are mostly cut to the letters used; not planned for 1.0.

## How it is checked

- `PageTextContract` (`:core:testing`) on the fake, MuPDF in process and the isolated engine: written, moved, restyled, undone, settled by a save, by protection and by copies, and the redo steps that stay.
- `MuPdfPageTextTest` compares the page before and after a save in every font, alignment and turn of the page.
- `PageTextTest` and `CanvasTypingTest` for the mode on screen, `TextOnPageEndToEndTest` for typing, saving and finding the text by search.
- `InteropFilesTest` writes a sample in each font, which `check-interop.py` compares in four readers and whose text Poppler and PDFium must read.

## Consequences

- A new way to write a document or copy its pages must go through `SettledDocument`, or the text goes out as a stamp.
- `own_journal.c` relies on the field `journal` of MuPDF's document; `PageTextContract` says after an update whether it still works.
