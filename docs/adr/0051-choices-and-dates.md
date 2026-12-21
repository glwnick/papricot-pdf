# ADR 0051: Checkboxes, radio buttons, choices and dates

Status: accepted, 2026-12-21 (Phase 3 task 4).

## Context

Fill & Sign mode fills text fields (ADR 0050).
Forms also have checkboxes, radio buttons, combo boxes (one value, from a menu, some taking typed text), list boxes (one value or several) and date fields.
A date field is a text field whose format script calls Acrobat's date functions (`AFDate_FormatEx("dd/mm/yyyy")`, `AFDate_Format(2)`, or their keystroke versions); MuPDF only recognizes `AFDate_FormatEx` in the widget's own format action, while real forms often keep the script on the parent field or in a stream.
MuPDF draws choices poorly for us: a combo box shows its value, which may be an export value ("de") instead of the text the option shows ("Germany"), and a list box shows its options from `/TI` with nothing marked as chosen.

## Decision

- **Values chosen in a list box are their own edit**: `DocumentEdit.ChooseOptions` (one journal step, "Choose options"), with the values in any order and returned in the order of the options; a single-select list takes at most one, and values not among the options are refused.
  A combo box still takes `FillField`, any text when it is editable; `FillField` on a list box is refused.
  `FormWidget.chosen` reads the values chosen in a list box (from `/V`, a string or an array, kept in option order), and its `value` is the first of them.
- **Date fields are found from their scripts** (`FieldScripts`): the format action, then the keystroke action, of the widget and up to 32 of its parents, as a string or a stream (UTF-16 after a byte order mark, else Latin-1, at most 64 KB).
  `DatePatterns` reads the first call of `AFDate_FormatEx`, `AFDate_Format`, `AFDate_KeystrokeEx` or `AFDate_Keystroke` with a quoted pattern or a number, the numbers indexing Acrobat's (and pdf.js's) list of formats.
  Such a field is `TextFormat.Date` with its `FormWidget.datePattern`.
- **The engine draws what a reader expects** (`FormFilling`, `ChoiceLooks`):
  - A combo box is given its option's shown text to draw (`setChoiceValue`), then its field's `/V` is set to the value itself in the dictionary, which MuPDF does not take as a reason to draw again (only `pdf_field_mark_dirty` sets the dirty flag).
  - A list box is drawn from its first chosen value, then gets `/V` (a string, or an array for several) and `/I` (the indices, sorted) on the field, and `/TI` moved so the first chosen option is in view when it was not.
    The rows of the chosen options are then marked in its appearance, in Acrobat's and pdf.js's color (`0.600006 0.756866 0.854904 rg`), inside the clip and before the text, where MuPDF writes the rows (`ListRows`: padding twice the border, lines 1.116 sizes apart, size 12 when the field says 0).
  - The original file is drawn as MuPDF draws it: a combo or list box without an appearance of its own shows MuPDF's (the export value, no marks) until it is changed.
- **A tap fills each kind its own way** (`FillMode.open`): a checkbox or radio button turns at once (`ToggleField`); a combo or list box opens a bottom sheet of its options (`FieldChoices`); a date field opens the system's date picker.
  - The sheet has one row per option, radio buttons for one value and checkboxes for several, the whole row the control, in a `LazyColumn` scrolled to the first chosen option (lists may have thousands).
    A choice is written at once; a field taking one value closes the sheet with it, a list taking several stays open, each choice a step of its own.
    An editable combo box has an "Other value" text field above its options, used with the keyboard's Done or the check button.
  - The date picker (Material's `DatePickerDialog`) opens on the field's date, read back with its pattern, or on today; OK writes the date in the field's pattern (`FieldDates`, Acrobat's `util.printd` letters with English month and day names, as the field's scripts read them), keeping a time the field had; Clear empties a field with a value.
    Two-digit years read as this century below 50 and the last from 50, as Acrobat's scripts do.
- **TalkBack hears each field's value**: checkboxes have a toggleable state and radio buttons a selected state, so TalkBack says whether they are on; combo and list boxes are drop-down lists whose state is the text of their chosen options; date fields are "date field"s with their value.
  Keyboard users reach fields with Tab and turn or open them with Enter, as any clickable.

## Consequences

- `FieldChoicesTest` covers each kind by touch, by keyboard and by TalkBack's click action, with the accessibility checks on; `DocumentFormsContract` covers `ChooseOptions` on the fake, MuPDF and the isolated engine; `ChoiceLookTest` checks the combo's shown text and the list's marks in the saved file and in the drawn page.
- A MuPDF update that changes how list boxes are laid out (`pdf-appearance.c`) moves the marks off their rows: `ChoiceLookTest` fails on it, and `ListRows` must follow.
- Dates are written in English names; a field whose pattern uses month names in another language is not one Acrobat's scripts write either.
