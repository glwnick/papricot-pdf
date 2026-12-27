# ADR 0046: Bookmarks into the outline, stamps and flattening

Status: accepted, 2026-12-17 (Phase 2 task 12).

## Context

`PLAN.md` asks for three edits that reach past one annotation.
Bookmarks are the reader's own (ADR 0026), kept by the app; a reader who sends the file on wants them in it, as the document's outline, which every reader shows.
Stamps are annotations of their own kind (Approved, Draft, a date, a picture) that review workflows use.
Flattening draws annotations into the page content, so that they look the same everywhere and can no longer be changed: forms sent on, signed pages, documents for print shops.

Every edit so far changed annotations of one page (ADR 0035), and `EditResult` reported the pages it changed.
An outline belongs to no page, and flattening every annotation changes many pages at once.

MuPDF offers both: `pdf_bake_document` flattens, and an outline iterator inserts entries.
Neither does what a reader would expect:

- `pdf_bake_document` asks for every appearance to be drawn anew first (`pdf_annot_request_synthesis`), which loses how the app drew ink (ADR 0040, through its outline) and a stamp's own look, and it places each appearance by mapping its box onto the whole rectangle (its `get_annot_transform`), which stretches a note's 16-point icon over its rectangle where MuPDF draws it unstretched ("no zoom", ADR 0043).
- `pdf_outline_iterator_insert` leaves the `/Count` of the entries above a new one as it was, which other readers use to know how many entries an open one shows.

## Decision

- **Edits for the whole document**: `DocumentEdit` holds `PageEdit`s, every edit so far, and edits that name no page: `FlattenAllAnnotations` and `AddOutlineEntries`.
  `FlattenAnnotations` flattens chosen annotations of one page, a `PageEdit` like a deletion.
  `EditResult.outlineChanged` says an edit, undo or redo changed the outline; `changedAnything` is that or a changed page.
  Each is one journal operation, one step to undo, kept in the edit log (format 7) for unsaved edits (ADR 0037).
  Through binder, document edits go in their own call (`editDocument`), as page edits are checked against their page.
- **Outline entries are written into the objects** (`OutlineEntries`): under one top-level heading at the end of the outline, named as the bookmarks panel is ("Bookmarks", in the reader's language), made if it is not the last top-level entry of that title already.
  The heading is closed (a negative `/Count`), so the outline the document came with reads as before until it is opened; the outline's own `/Count` is worked out again from its top-level entries.
  Each entry goes to the top of its page (`[page /XYZ null top null]`, keeping the zoom and the place across), titled with the bookmark's name, or "Page" and the page's label.
  An entry already under the heading, by title and page, is not added again; adding only those makes no step, and the reader is told they are all there.
  Finding them runs outside the edit's journal operation, where MuPDF takes no new object, so it reads the outline as it is; only the edit itself makes an outline written in the catalog (which PDF does not allow, but readers read) an object of its own, as entries name their parent (`DirectOutlineTest`).
  At most 1,000 entries of 200 characters at a time, so an edit stays well inside a binder transaction.
- **Flattening is the app's own** (`Flattening`): each annotation a reader sees is drawn as MuPDF draws it, with its own appearance stream, placed where `pdf_annot_transform` and `pdf_annot_display_rect` put it (`AnnotationTransform`, a port: no-zoom and no-rotate included), then deleted with its pop-up.
  The appearance becomes a form XObject of the page (`/Resources /XObject`, inherited resources given to the page first), drawn after the page's content as `q matrix cm /Name Do Q`.
  The page's content is wrapped so that what it leaves of the graphics state does not reach the drawing: as many `q` before it as it has unopened `Q`, and as many `Q` after it as it leaves `q` open (`ContentBalance`, counted as `pdf_count_q_balance` counts, skipping strings, comments, dictionaries and inline image data), and always one pair more around it all.
  Many writers turn the page upside down with a `cm` outside any `q`, which balanced content still leaves behind; MuPDF adds the pair only when it finds such an operator, the app always, which costs nothing.
  An annotation whose appearance MuPDF draws without one in the file (it keeps those out of the file, in its local objects, where an operation does not see them) is first given one written into the file (`requestSynthesis`, then `PDFPage.update`).
  MuPDF wrote none for a stamp whose name is not one of the standard's, so another app's stamp without a look, shown as "DRAFT" or by its name, was gone once flattened; `stamp_looks.c` has it written (2026-12-27).
  What a reader does not see stays an annotation: hidden, invisible or print-only (`NoView`) annotations, those in optional content (`/OC`), pop-ups, links and form fields.
  A flattened note takes its thread with it: replies are drawn as they are, and a reply's hidden status is deleted.
  Flattening nothing makes no step.
- **Stamps** are Stamp annotations made by their own edit, `AddStamp`, as large as fits in the box the reader placed it in, keeping their proportions, centered in it.
  - **Words** (`Stamp.Words`): a title over an optional second line (the date, for a date stamp), centered in a rounded frame, in one color, laid out by MuPDF's HTML engine (`Story`) as text boxes are (ADR 0042), so they are written in the reader's language and script, with fonts embedded.
    They are drawn into a display list, which becomes the stamp's appearance (`PDFAnnotation.setAppearance`), and the stamp is as large as that look.
    Their `/Name` is never one of the PDF format's fourteen standard names: MuPDF draws a stamp of a standard name again in English capitals whenever it changes, over the look written.
    The app names them as Acrobat names its business stamps (`SBApproved`, `SBDraft`, and so on), which tells other apps what they are; `/Contents` says the title and the second line, for the annotation list and screen readers.
    Each line reads in its own direction (`dir="rtl"` when its first strong character is right to left), as MuPDF's HTML engine reads every paragraph left to right unless told: a Hebrew date under a Latin title reads right to left.
  - **Pictures** (`Stamp.Picture`): a PNG or JPEG of at most 4 MB, which MuPDF embeds as the stamp's image (`setStampImage`) and draws stretched over the stamp; its proportions are the picture's.
    The app reads the picture the reader picks through the system picker, makes it at most 2,000 pixels across and encodes it again (PNG if it has transparency, else JPEG), so it is small, holds nothing but its pixels (no place or camera details) and fits the edit log's records (ADR 0037).
    Through binder the picture goes in shared memory, as a document opened from memory does (ADR 0004).
  - Stamps move and resize as other kinds whose look is kept (ADR 0044); their color does not change.
- **The stamp tool** of annotate mode (ADR 0038) places the chosen stamp where the reader taps, two inches wide, centered on the tap and within the page.
  Its sheet shows the built-in stamps as they are written (Approved, Not approved, Draft, Final, Completed, Received, For comment, Confidential, Void, each in a color of its own, its title in capitals in the reader's language), "Add today's date" (in the reader's medium date format) and "Picture…".
  The chosen stamp and the date switch are settings; a picture is kept with the open document in memory only, never written anywhere but into the document.
- **The viewer**: "Flatten into the page" in the selection's menu (ADR 0044) flattens what is selected; "Flatten annotations…" in the document's menu asks first, then flattens every annotation, with Undo in the message.
  "Add to the document's contents" in the bookmarks panel adds every bookmark, with Undo in the message; on a phone the panel closes, for the message to show.
  Both start editing through `SignatureConsent` (ADR 0036) and are offered for PDFs only.
  The table of contents is read again once the outline changed (`DocumentChanges.outlineVersion`), showing what it had meanwhile; a change of the outline alone marks no page changed (`PageVersions`).

## Alternatives considered

- **MuPDF's `pdf_bake_document`**: one call, and it also flattens form fields, but it changes how ink and stamps look and stretches notes, which defeats flattening's promise that the page looks as it did.
- **MuPDF's outline iterator**: simpler, but it writes outlines that other readers count wrongly.
- **The bookmarks as the whole outline**: replacing a document's own outline loses what its author wrote.
- **Flattening form fields too**: a filled form flattened is a common need, but it is task 14's (forms), where a field's value and appearance are worked out; until then they stay fields.

## Consequences

- MuPDF's Java binding has two calls that drop the caller's reference to the object they are given: `PDFDocument.addObject` (which also gives back the object in place of the reference) and `PDFObject.push(PDFObject)`; letting go of that object afterwards, as `using` does or the garbage collector would, frees an object the document still holds.
  The engine never calls either: `addOwnObject` (`createObject` and `writeObject`) and `append` (`put` at the array's end) do the same safely.
- A flattened annotation is gone for every app; only undo, while the document is open, brings it back.
- An annotation without an appearance stream is drawn by each app as it sees fit; flattened, it keeps MuPDF's look, the one the reader saw, so another app may show it a little differently than it did before (Poppler's squiggles, for one).
- The heading's title is in the reader's language when it is made; adding again in another language makes a second heading.

## Tests

- `DocumentWideEditsContract` on the fake, MuPDF in process and the isolated engine: flattened annotations look as before (whole pages compared) and are gone with their threads as one step, undone and redone; every page flattened as one step, with form fields kept; nothing to flatten makes no step; an id not on the page is refused; outline entries under their heading at the end, undone and redone; those already there are not added again; pages outside the document are refused.
- `DocumentSavingContract`: a flattened document with new outline entries saved, checked and opened again, its square still drawn where it was.
- `FlatteningStateTest` with MuPDF: a page whose content turns it upside down outside any `q` keeps its flattened annotations where they were.
- `ContentBalanceTest` and `AnnotationTransformTest` on the JVM, `EditLogFormatTest` for every kind of edit, `DocumentOutlineTest` for reading the outline again after a change.
- `StampsContract` on the fake, MuPDF in process and the isolated engine: words as large as fits and centered, as one step with undo and redo, in any script; a picture in its own proportions, with no color or text; bytes that are no picture refused, changing nothing; stamps moved and resized keeping their look. `DocumentSavingContract` saves both kinds and opens them again.
- `StampLookTest` with MuPDF: words drawn in their color inside the stamp only, in Latin, Hebrew, Japanese and Arabic; each line reading in its own direction; a picture over the whole stamp.
- `StampPicturesTest` on devices: a large photo made smaller and a JPEG, transparency kept as a PNG, a picture made smaller until it fits, a file that is no picture refused.
- `StampTest` on devices: a tap places the shipped stamp centered there under the reader's name; the stamp chosen in the sheet, with the date, is kept and placed; a picture is placed in its own proportions and can be chosen again after a built-in stamp.
- `SelectAndEraseTest`, `AnnotationsPanelTest` and `BookmarksTest` on devices: flattening a selection as one step, flattening everything from the menu after the question (and nothing after Cancel), the list following it and Undo, and the bookmarks added to the contents once, taken out by Undo, and shown by the table of contents at once.
