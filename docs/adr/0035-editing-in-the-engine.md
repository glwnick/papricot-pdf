# ADR 0035: Editing in the engine

Status: accepted, 2026-12-13 (Phase 2 task 1).

## Context

Phase 2 makes Papricot an annotator: highlights, ink, shapes, text boxes and notes, which people make, change, delete, undo and redo, and which other apps must read as they would their own.
Every later task of the phase (saving, recovery, the annotate mode and each tool) needs the same base: an engine that reads the annotations of a page as plain types, changes the document one step at a time with undo and redo, and tells the viewer what to draw again.
The engine runs in an isolated process (ADR 0004), and MuPDF may only be called by one thread at a time per document (ADR 0002).

MuPDF already has what an editor needs underneath:

- a journal (`PDFDocument.enableJournal`), where changes between `beginOperation` and `endOperation` become one named step that `undo` and `redo` take back and make again, `abandonOperation` drops, and that can be saved and loaded again (`saveJournalWithStream`, `loadJournalWithStream`), though only together with a snapshot of the document that the Java binding does not offer (`docs/adr/0037-unsaved-edits.md`);
- annotations as objects (`PDFPage.getAnnotations`, `createAnnotation`, `deleteAnnotation`, `PDFAnnotation` getters and setters), with appearances it draws itself for annotations that have none (`PDFAnnotation.update`, `PDFPage.update`).

What MuPDF does not say is what a step changed on screen, and it has a few habits that decide what the engine reports.

## Decision

- **The API is in `:core:engine-api` and `:core:model`, in plain types** (`Editing.kt`, `Annotation.kt`).
  `DocumentSession` is a `DocumentEditing`: `annotations(page)` lists the annotations of a page as `Annotation`s: an id, an `AnnotationContent` (kind, bounds, colors, opacity, border width, text, author, the annotation it replies to, and its points: quads, ink strokes, vertices or a line) and the dates the file gives.
  `edit(DocumentEdit)` adds, changes or deletes one annotation as one step; `undo`, `redo` and `editState` take steps back and forth and say whether that is possible and whether the document has unsaved changes.
  Each of these returns an `EditResult`: the areas of each page that look different now (`PageChange`), the state afterwards, and the id of an added annotation.
- **An annotation's id is the number of its object in the file**, which stays the same across undo and redo and needs no table of our own.
  An annotation without an object of its own (written straight into the page's list) cannot be named, so it is not listed; nor are links, form fields and pop-up windows, which are not marks a reader makes.
- **The engine keeps only what a kind has** (`AnnotationKind.hasBorder`, `hasInterior`, `hasQuads`, `hasVertices`, and `AnnotationContent.normalized`), as MuPDF does: a note has no border and a highlight no fill, whatever the caller asks for.
- **An annotation has at most 100,000 characters of text and author and 50,000 points** (`AnnotationContent.MAX_TEXT`, `MAX_POINTS`), far more than any app makes.
  One larger is not listed: every annotation then fits one binder reply on its own, and a list is sent in parts, as many annotations as fit a reply at a time (`EngineSessionBinder.annotations`, `AnnotationParcels`, `EditReplies`).
- **For kinds drawn in a rectangle, the bounds are the shape's own rectangle**, MuPDF's: the line a square's border is centered on, which runs half a border inside the file's `/Rect`.
  For kinds drawn through points, the engine works the bounds out from the points.
  MuPDF only works the shape out when it draws the page, and not again after an undo, so `annotations` brings the page up to date first (`PDFPage.update`): what it reports never depends on whether the page was drawn.
- **Each edit is one journal operation, named for what it does** (`DocumentJournal`) ("Add Square", "Delete annotation"), switched on by the first edit, under the document lock and not cancellable once it holds it: an edit is made whole or not at all.
  An edit that refers to an annotation that is not on its page, or that changes an annotation's kind, is refused before the operation begins, so it leaves no step behind; one that fails inside MuPDF is abandoned and reported as damage of the page.
  Documents other than PDF have no annotations and cannot be edited.
  Undo with nothing to undo is the caller's `IllegalStateException`; across processes it travels as its own reply code (`ERROR_NO_STEP`), since binder carries the engine's exceptions only for arguments and closed sessions.
- **The journal keeps what each of its steps changed on screen** (`DocumentJournal.steps`, by the journal's position): the bounds of the annotation before and after the edit, which `undo` and `redo` report again.
  After an edit, the display list of its page is dropped; after an undo or redo, which MuPDF applies to the whole document, every display list is.
- **MuPDF forgets the fonts, pictures and color spaces it added when an edit is undone, made again or given up** (`undone_resources.c`, linked with `--wrap`).
  It remembers them by the numbers of their objects to add none twice, and kept on referring to those an undo had taken away: a picture placed again after an undo was not in the saved file.
- **Files that were repaired, are encrypted or have signature fields can be edited**; the session says which they are (`DocumentInfo.repaired`, `security`, and now `signatureCount`, from `PDFDocument.countSignatures`), and task 2 decides what the reader is told before saving.
- **The viewer draws again only what changed** (`PageRenderer.redraw`): the cached images of a page that show any of a change's areas are marked stale (`PageImageCache.markStale`) and rendered again like missing ones, the visible ones first, while the old ones are still drawn, so an edit never leaves a hole on screen; renders of the page that were on their way when the edit came are started again.
- **The contract is `DocumentEditingContract`** (`:core:testing`), run on the fake, on MuPDF in the test process and through the isolated engine, against `annotations.pdf` (`tools/fixtures/make_annotations.py`), which has the annotations other apps make without appearance streams, a page whose media box is away from the origin, and an unsigned signature field.
  The fake keeps a copy of each page's annotations with an undo history of whole pages and paints filled annotations; it reports bounds of point-drawn kinds as their points' box widened by half the border, which the contract accepts from any engine.
  `HostileEngineTest` checks replies of the wrong shape, and `CorpusEngineTest` reads the annotations of the first ten pages of every corpus file.

## Consequences

- Task 2 saves the journal's result; task 3 keeps the edits as a log of their own and makes them again through the journal (`docs/adr/0037-unsaved-edits.md`).
- Undo and redo of a step MuPDF made itself, which no edit of ours does, report no change; the display lists are rebuilt in any case.
- Text that an annotation adds to a page (a text box) is not yet part of the page's text for selection and search; the annotation list will show it instead.
- The page previews of the page scroller keep their own cache and are not drawn again after an edit yet; the annotate mode (task 4) adds that.
