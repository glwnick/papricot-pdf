# ADR 0049: Forms in the engine

Status: accepted, 2026-12-20 (Phase 3 task 1).

## Context

Phase 3 makes Papricot fill forms.
Every later task of the phase (the Fill & Sign mode, each kind of field, field navigation, form scripts, saving filled forms) needs the same base: an engine that reads the fields of a page as plain types and fills them one step at a time, with undo, redo, saving and the keeping of unsaved edits that annotations already have (ADR 0035, 0036, 0037).

MuPDF has what a form filler needs underneath:

- `PDFPage.getWidgets` lists the widgets of a page, the places where fields are shown, as `PDFWidget`s with their field's type, flags, maximum length, text format and choices;
- `PDFWidget.setTextValue`, `setChoiceValue` and `toggle` fill a field as a reader would, running its keystroke and validation scripts when scripts are on (task 6), and mark every widget of the field to be drawn again.

Its Java binding passes text to Java through `NewStringUTF`, which aborts the process on bytes that are not modified UTF-8 (ADR 0024).
Text strings reach it as UTF-8 that MuPDF made itself, which Android takes, characters beyond the Basic Multilingual Plane included (the contract checks one); names hold any bytes the file gives them.

## Decision

- **The API is in `:core:engine-api` and `:core:model`, in plain types** (`Forms.kt`, `FormField.kt`).
  `DocumentSession` is a `DocumentForms`: `formWidgets(page)` lists the widgets a reader sees on a page as `FormWidget`s, each with its field's state: kind, fully qualified name, label, value, the state a checkbox or radio button turns on to, choices (the value each sets and the text it shows), flags (read-only, required, multiline, password, comb, multiple choices, editable, keeps one on), maximum length and text format.
  A field shown in several places has a widget in each, and all show the same value.
  The widgets come in the page's tab order (ADR 0052).
- **A widget's id is the number of its object in the file**, as an annotation's is (ADR 0035); widgets without an object of their own, and hidden ones, are not listed.
- **Fields are filled through `DocumentEditing.edit`, as one step each**: `FillField` gives a text field or combo box a value, `ChooseOptions` chooses the values of a list box (ADR 0051), `ToggleField` turns a checkbox or radio button.
  So undo, redo, `DocumentChanges`, the signature questions, saving and the kept edits treat fills as they treat annotations, with nothing of their own.
  The journal names them "Fill field" and "Toggle field".
- **An edit the field cannot take is refused before the operation begins** (`FormFilling.check`), as `IllegalArgumentException`: a read-only field, a push button or a signature field, a line break in a field of one line, more characters than its maximum length, a choice a list does not have (an editable combo box takes any text), a toggle of anything but a checkbox or radio button.
  A value the field has already, a radio button that is on in a group that keeps one on, and a value the field's own scripts refuse inside the operation change nothing and are no step (an `EditResult` without changes).
- **A fill reports the widgets of the whole field as changed, on every page that shows one**, as a field may be shown on several pages and a radio group's other buttons turn off with it.
  The pages are found from each widget's `/P`, read against the page tree once (no edit adds or moves pages); a widget that names no page is taken to be on the page it was found on.
  Each of these pages is brought up to date inside the operation (`PDFPage.update`), so the new appearances belong to the step, rather than to whichever step is the last when the page is drawn next, which MuPDF's implicit operations would otherwise join (ADR 0046 found the same for annotations).
- **Names are read from their printed form, never through the binding's `asName`**: a button's value and the states its appearances name (`FormValues`), decoded as UTF-8 from the bytes `PDFObject.toString` escapes.
  A field's label is its `/TU`, empty for none: MuPDF's `getLabel` falls back to the field's name, which would make every field look labeled.
- **A password field's value never leaves the document.**
  `FillField` says whether its field is one (`isPassword`), which `toString` hides, and so does `FormWidget.toString`; the edit log refuses to write one (`EditLogValues`), and once a password is typed into a document, `EditKeeper` forgets its kept edits and keeps none until the document is saved or its changes discarded.
  A crash then loses the edits since the last save, which is the price of never writing a password to storage of the app's own.
- **A widget has at most 100,000 characters of text and 5,000 choices** (`FormWidget.MAX_TEXT`, `MAX_OPTIONS`), far more than any form, so each fits one binder reply on its own; a page's widgets are sent in parts, as annotations are (`FormParcels`, `EngineSessionBinder.formWidgets`).
- **The contract is `DocumentFormsContract`** (`:core:testing`), run on the fake, MuPDF in the test process and the isolated engine, against `forms.pdf` (`tools/fixtures/make_forms.py`): one field of each kind with the options that change how it is filled, a field shown on two pages, two radio groups (one keeps one on), a hidden field, text fields without appearance streams.
  The fake (`FakeForms`) treats the widgets of one name as one field and runs no scripts.
  `HostileEngineTest` checks widgets of the wrong shape and lists without end, and `CorpusEngineTest` reads the form of the first ten pages of every corpus file.

- **A widget says how its text is drawn** (`FormWidget.text`: font size, color, alignment, border width and the quarter turn of its text), from its default appearance, `/Q`, border and `/MK /R` less the page's `/Rotate`, so the viewer can show text being typed as the engine will draw it (ADR 0050).
  `DocumentInfo.fillableWidgetCount` counts the widgets a reader can fill, read with the signature fields in one visit of each field (`FormFields`), so a document can say at once that it has a form.

## Consequences

- Form scripts (calculations, formats, validation) are switched on in task 6; fields they calculate on other pages will be reported as changed then.
- A list box takes several values through `ChooseOptions`, which writes `/V` and `/I` itself, as MuPDF's `setChoiceValue` takes one (ADR 0051).
- Text typed into a field beyond the Basic Multilingual Plane is kept and read back as typed, but drawn with the field's font, which rarely has such characters.
- A document whose password fields were filled is not protected against a crash until it is saved.
