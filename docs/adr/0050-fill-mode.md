# ADR 0050: Fill & Sign mode and text fields

Status: accepted, 2026-12-20 (Phase 3 task 3).

## Context

The engine reads and fills form fields (ADR 0049).
The reader needs a way into filling, fields that are easy to find and tap on a phone, and typing that looks like the result: a field typed into must show its text where, how large and how aligned the page will show it once written, or the page jumps when the field closes.
Real forms are dense: the W-9 has dozens of fields on a page, many of them a few points apart, and comb fields (one character per box) for numbers.
The filled file must open with the same values in every other reader, which neither Poppler nor Ghostscript can tell us here (no form reader in their command-line tools), while PDFium and pdf.js can.

## Decision

- **Fill & Sign is a mode, as annotating is (ADR 0038)**: `FillMode` drives it and `EditModes` holds both, so only one is on at a time.
  It starts from the top bar (a button when the document has fillable fields, else an entry in the overflow menu) or from a notice the document shows once when it opens with fillable fields (`FormNotice`, from `DocumentInfo.fillableWidgetCount`).
  The notice goes as soon as an edit mode starts or the reader searches, so its action never starts a second mode.
  Starting goes through `SignatureConsent.startEditing` like every way into editing.
  While it is on, links and text selection are off, the page scroller is hidden, the top bar has Done, undo and redo, and back closes the open field, then leaves the mode.
- **Fillable fields are marked on the pages** (`PageFields`): a soft fill in `onPaperColor()` at 12 % over each fillable widget, none over read-only ones, push buttons or signatures (task 8).
  A page's widgets are read only while the mode is on, once the view has settled (`ReadPageFields`, as notes are, ADR 0043), and again after each fill (`DocumentChanges.pageVersions`).
- **Each field takes touches in at least 48 by 48 dp, and two fields' areas never overlap** (`apart`): where grown areas would overlap but the fields do not, the gap between them is split at its middle, along the axis with the larger gap.
  On dense forms a field's area is then smaller than 48 dp, as a link's is (ADR 0021): the page decides the room there is, and the reader zooms in.
  The accessibility checks in the Compose tests run before each action and fail on a smaller target, so `FillModeTest` lays the fixture's fields out in one column of a narrow page.
- **A tapped text field opens in place** (`FieldEditors`): a Compose text field over the widget, its old text covered with the paper inside the border, an outline just outside the widget, and its text placed as MuPDF will write it (`pdf-appearance.c`): padding twice the border, the default appearance's size, or for size 0 the largest that fits one line or 12 pt for several, the first baseline 0.8 of the size below the top of a centered line (one line) or 1.116 of it below the inner top (several), and a comb field's characters centered in their boxes (a monospaced style with letter spacing and indent).
  Fields lie on the page, which has no layout direction: they are laid out left to right whatever the screen's direction, their text takes its own (`TextDirection.Content`), and alignments are the page's, absolute.
  A single-line field in a right-to-left layout once scrolled from the right, past room kept there for the cursor, and stood 9 px off the page's own drawing (`FillModeTest`).
  A field whose appearance turns its text (`/MK /R`, less the page's `/Rotate`: `FieldText.rotation`) is edited in a box as long as its lines, turned the same quarter turn over the widget, so text written up a tall field is typed up it.
  The box measures itself without the screen's bounds, as a field zoomed in, or turned, can be wider than the screen.
- **The keyboard follows the field** (`keyboardOf`): digits for number formats, a phone pad for special formats (postal codes, phone and social security numbers), a password keyboard that learns nothing (`PrivateKeyboard`) for password fields, Next for one line (ADR 0052).
  One line turns line breaks into spaces; a field takes at most its maximum length in code points, as the engine counts them, and what goes beyond is cut from the end of what was typed or pasted (`FieldInput`).
  A value from the file longer than that can be shortened, a character at a time, but grows no longer; the engine writes it only once it fits.
- **A value is written when its field closes**, as one `FillField` step: Next, a tap elsewhere, another field, back or Done in the bar, and the screen going away (the activity recreated, the viewer left), so nothing typed is lost.
  Unchanged, it writes nothing.
  The edit runs in the document's scope (`ShownFile.startEdit`), not the screen's, so a screen that goes away at once does not cancel it; annotations added in annotate mode go the same way.
  Until the pages show the written value, the field is drawn over them as typed (`CanvasFilling.pending`), so it never flickers back to the old value.
  While a field is open, undo and redo act on its text; otherwise on the document's steps.
- **TalkBack names a field by its label, kind and value** ("Your name, text field", with "required" and "Filled in, hidden" for a password, whose value is never said).
- **Typing must show each character within a frame**: `FillBenchmark.typeIntoField` types a line key by key into a field of `form-10.pdf` (ten pages of 60 fields), gated as the flings are, with a frame overrun target of 0 at P99 on the phone emulator and on real devices.
- **Filled files are checked in other readers**: `FillFormEndToEndTest` (`:e2e`) fills three fields of the corpus's W-9 (one line, an address, a comb field) as a reader does, saves, reopens and checks the values, fills the whole of VA form 21-0966 (ADR 0052), and leaves the files and their values for `tools/corpus/check-filled.py`, which runs `roundtrip.py --filled`.
  It requires the file no worse in qpdf, the values in the file (and every other text field unchanged), the same values read by PDFium and pdf.js, and each page drawn by Poppler, Ghostscript, PDFium and pdf.js as before outside the filled widgets and, inside them, something new that lies where PDFium draws it.
  In a field that was empty, only what the fill added is compared with PDFium's, clear of the form's own lines; those (a frame, the lines of a comb) must still be there as the same reader drew them before.
  Readers draw thin lines in widths of their own, and a light line between two pixels is spread over both, so comparing whole drawings rejected VA form 21-0966 although every reader showed its values.
  A field that had a value is still compared whole, so an old value left behind is found.
  PDFium renders through its form filling, as Chrome shows a form, and pdf.js prints the widgets' appearances, as Firefox prints them: on screen Firefox lays its own fields over text fields, so its canvas holds none.
  The self-test fills the W-9 with qpdf and requires failures for another value, no appearances, no change and a drawing over the page; on drawings of one field it requires failures for lines gone, text elsewhere, other, missing or added to, and an old value left.

## Consequences

- Checkboxes, radio buttons and choices are filled as ADR 0051 describes, ADR 0052 goes from field to field, and ADR 0053 runs the form's own checks and calculations.
- A static XFA form, such as the W-9, keeps its XFA data with the old values; Acrobat may show those instead of the filled fields until task 7 decides how XFA forms are treated.
- Fields on dense pages may have small touch areas at the zoom that fits the page.
- `check-filled.py` adds about a minute to the device gate.
