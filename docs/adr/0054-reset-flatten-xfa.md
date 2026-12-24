# ADR 0054: Resetting and flattening forms, required fields, XFA

Status: accepted, 2026-12-24 (Phase 3 task 7).

## Context

A reader may want to start a form over, or to send it so that what they filled in can no longer be changed.
A form can also say that some of its fields must be filled in, and it can carry a second version of itself in XFA, a form language of its own that PDF 2.0 dropped and no open-source engine shows in full.

What the corpus showed:

- One real form has 6,852 fields (`opm-sf86.pdf`).
  MuPDF merges the journal of nested changes in a time that grows with the square of their number, and copies its table of objects for each new appearance while pages are loaded, so removing every field the plain way did not end within ten minutes.
- Of its forms with XFA, the real ones repeat in it the fields their pages have; the others have one page that asks the reader to wait or to get another app.
- Files hold widgets without a type or a name, which MuPDF does not draw, and page trees that count pages they do not have.

## Decision

### Resetting

- **`DocumentEdit.ResetForm` gives every field its default (`/DV`), or nothing where it has none, as one step.**
  It takes hidden and read-only fields too, whose values belong to the form as much as the others, and leaves push buttons and signatures.
- **Nothing is calculated again**, as the defaults are the form's own; scripts run only to write the values in their formats.
- A form that holds its defaults already is not changed, and makes no step.

### Flattening

- **`DocumentEdit.FlattenForm` makes each field part of its page, looking as the app shows it, as one step.**
  It shares the drawing with the flattening of annotations (ADR 0046).
  A field without an appearance, and every field of a form that asks for new ones (`NeedAppearances`), is drawn first.
- Hidden fields, and widgets without a type or a name, which nobody sees, are removed without being drawn.
- **Signature fields stay**, with those a reader cannot see now but could later (`NoView`, optional content); the tree of fields keeps only what they need.
- Once a form is flattened, the viewer offers neither to fill it in nor to reset or flatten it; Undo brings it all back.
- Changes are made page by page in nested operations that merge by halves (`inNestedOperations`), and fields that show nothing go before their page is loaded.
  The form of 6,852 fields takes 1.0 to 1.4 s.

### Required fields

- **Before a save, or a saved copy, the reader is told how many required fields are still empty, and can save anyway.**
  It is the form's wish, not a rule of the app: nobody is kept from saving.
  "Show fields" opens the list of fields with only those.
- Only of a form the reader filled in here: not one they only read or annotated, nor one they just reset.
  Saving anyway is not asked about again until more is filled in or more is missing.
- `DocumentForms.countMissingFields` counts them from the widgets' dictionaries, without loading a page.
- For a copy, the question comes before the system's file picker, so declining leaves no empty file behind.

### XFA

- **A form with XFA whose pages have its fields (`XfaForm.Static`) is filled in as any other**, and says once, as it opens, that this version is the one to fill in.
- **One whose pages do not show it (`XfaForm.Dynamic`) says that it cannot be shown here** and to open it in the app it was made for.
  The document's own page still shows; the properties sheet says the same for later.
- **Filling in, resetting or flattening removes the XFA version in the same step**, as an app that reads it would show its old values over the new ones.
  It stays in a signed document, where removing it counts as tampering, unless the form is flattened, which leaves it nothing to describe.

## Alternatives

- Blocking a save while required fields are empty: a form is often filled in over days, and the reader's work must never depend on it.
- Updating the values in the XFA data: it would need the form's own bindings and scripts, for apps that read the fields as well.
- Recalculating after a reset: the form's defaults would be overwritten by what its scripts make of them.

## Consequences

- `WholeFormContract` runs on the fake, MuPDF in process and the isolated engine; `WholeFormDetailsTest` covers the shapes of files the fixture does not have.
- `CorpusFlattenFormsTest` resets, fills in, saves and flattens the 151 forms of the corpus, compares the app's own images of them before and after, and requires each edit within 5 s.
- `tools/corpus/check-flattened.py` then compares each flattened form in Poppler, Ghostscript, PDFium and pdf.js with the filled one, whose fields it first turns into plain stamps with the same appearances: readers draw their own idea of a field, but all draw a stamp as it is.
  Fields without a stored appearance are left out of the comparison.
  It first checks itself with a form that lost one text, which every reader must report.
- Ghostscript and pdf.js ignore the flag that keeps an annotation upright on a turned page, so one file differs in them before it is flattened; it is listed with its reason.
- In a form that asks for new appearances, MuPDF draws a list box without marking its chosen rows, so a flattened one shows none, as on screen.
