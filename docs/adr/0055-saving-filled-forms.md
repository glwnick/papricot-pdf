# ADR 0055: Saving filled forms

Status: accepted, 2026-12-24 (Phase 3 task 8).

## Context

A form is filled in to be sent to someone else, who opens it in another app.
That app must show the same values, and a signature the form carries must stay valid.
Files are saved incrementally wherever MuPDF allows it (ADR 0036), which keeps signatures; what readers show was checked for one form only (ADR 0050).

Filling in every field of the 152 forms of the corpus, saving them and reading them in Poppler, Ghostscript, PDFium and pdf.js showed five faults, most of them not visible in the app:

- 31 forms ask readers to draw the fields themselves (`/NeedAppearances`), and still did once saved: each reader drew them in its own way, and Ghostscript the old drawings or nothing.
- A combo box kept the index of the option chosen before (`/I`) beside its new value, and pdf.js shows the option of the index.
- Several files draw every button of a radio group as on while the group holds one value.
  MuPDF goes by the drawing, so a tap on another button changed nothing.
- A checkbox or radio button without a drawing was turned on without one: MuPDF draws it for the screen only, and Poppler and Ghostscript showed nothing.
- A checkbox with one drawing for both its states looked the same turned on and off.

## Decision

- **Once a form that asks readers to draw its fields is filled in or reset, all its fields are drawn into the file and it no longer asks**, in the same step (`AskedDrawings`), so an undo brings the request back.
  A form nobody changed keeps asking.
  So does a signed one: drawing its other fields would change what was signed, and the fields filled in are drawn as in every form.
- **A combo box that is filled in, a field a script sets and a field that is reset lose `/I`**; a list box gets it again from its new choice.
- **A radio button drawn as on though its group has another's value counts as off**, which the app already showed in its own marks, and turns on when tapped, alone (`FieldDrawing.readyButtons`).
- **A button without a drawing for each state gets them when its field is turned on or off**, and its on state is `Yes`, as MuPDF takes it.
- **Every form of the corpus is checked with every field filled in** (`CorpusFormsTest`, then `tools/corpus/check-filled.py`):
  - the file, PDFium and pdf.js hold the values the engine says;
  - every filled field shows something new (of a group of buttons, one does), and each reader draws in it what the engine does: at least 95 % of what one draws lies within 2 pixels of what the other draws, at 100 dpi;
  - around the fields, the pages look as before;
  - what a reader does in its own way is listed with its reason in `filled-known-differences.tsv`, and an entry that no longer happens fails the check.
- **A signed form is checked in `pdfsig`** (`SignedFormTest`): `signed-form.pdf`, signed with a key that was thrown away and allowing form filling, keeps its signature valid after one and after two saves, each of which only appends.
  The same file with one signed text altered must be called invalid.
- **Each kind of field has a file of its own in the interoperability set** (ADR 0047), compared with the engine's image in each renderer.

## Alternatives

- Leaving `/NeedAppearances` in place, as the fields filled in have their drawings: readers that honor it draw all fields again in their own way, and those that do not show the old drawings of the others.
- Removing it without drawing the other fields: some of them have no drawing, or an old one.
- Comparing each reader only with itself before and after: thin lines and gray fields made that both too strict and too loose, and it does not say whether the text is the right one.

## Consequences

- `AskedDrawingsTest`, `ButtonDrawingsTest` and `ChosenOptionTest` cover the five faults on small forms, with undo and redo.
- The first change of a form that asks for its drawings takes as long as drawing all its fields.
- A button's text or tick is drawn by MuPDF, not taken from the form's own font, where the file has no drawing.
- `check-filled.py` takes about two minutes for the forms of both emulators, which mostly write the same files.
