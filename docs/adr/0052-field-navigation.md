# ADR 0052: Going from field to field

Status: accepted, 2026-12-22 (Phase 3 task 5).

## Context

Fill & Sign mode fills every kind of field with a tap on it (ADR 0050, ADR 0051).
On a phone, a form filled that way is mostly scrolling and aiming: fields are small, the keyboard covers half the page, and the next field is easily missed.
A form says itself in which order its fields are meant to be filled: each page's `/Tabs` names rows, columns or the structure of the document, and most forms of the test corpus name the structure.

## Decision

- **The engine lists a page's widgets in its tab order** (`TabOrder`), so every user of `formWidgets` gets the same order without a call of its own: `/Tabs` `R` by rows, `C` by columns, `S` by the structure tree (then widgets outside it, by rows), `A` and `W` as the page lists them, and by rows when the page does not say.
  Rows and columns start from the right when `/ViewerPreferences` has `/Direction /R2L`.
  - Rows are bands of what all their fields share (`TabRows`), so a tall field at the side does not join the rows beside it into one.
  - A widget's place in the structure is found from its `/StructParent` through the parent tree and up `/P`, with the paths remembered and bounded, as a hostile file may make them endless.
- **`FormPages` goes from field to field over the pages**, skipping read-only fields, push buttons and signatures.
  It reads one page at a time, never again one known to have no field, and stops once it met as many fields as the document has (`fillableWidgetCount`), so the end of a short form in a long document is found at once.
  With no field chosen yet, it starts on the page the reader is on.
- **Going to a field shows it and gets it ready** (`FieldTour`): the field left is written, the pages jump only if the field is not wholly in sight between the bars and above the keyboard, a text field opens, and any other is ringed, waiting for a tap or Enter.
  A button is never turned, and no sheet opened, only because the reader passed by.
  Each button of a radio group is a stop of its own.
- **Three ways lead there, all the same**:
  - a pill at the bottom, above the keyboard, as search's: the list of fields, the name of the field the reader is at, previous and next;
  - the keyboard's action on a field of one line, Next instead of Done (a field of several lines keeps its line breaks and uses the pill);
  - Tab and Shift+Tab, taken only while the keyboard's focus is on the pages, so they move through bars, panels and sheets as everywhere else.
- **The ends say so**: the open field closes, the pill says "No more fields" and its button that way is off, and the way back returns to the field at that end.
  Tab past an end goes to the first control of the top bar, so a keyboard user is never caught in the form.
- **The list of fields is a `SidePanel`** (`DocumentFieldList`): one row for each field, however many places show it, with its name, what it holds and its page, read page by page while the panel is open, from the reader's page, as the annotation list is (ADR 0045).
  Required fields still empty say so, and when the form has required fields a chip shows only those, with their number.
  A password is only "filled in": its value is not kept in the list.
- **A field without a label is called by the end of its name**: "f1_01" for `topmostSubform[0].Page1[0].f1_01[0]`, two parts when the last is only a number.
- **The ring is drawn just outside a field**: inside, it filled a checkbox of 8 points at the zoom that fits the page, which then looked checked.

## Consequences

- `TabOrderTest` covers each value of `/Tabs`, right to left and broken structure; `FieldTourTest` the pill, the keyboard's Next, Tab and Shift+Tab with real key events, and the list, with the accessibility checks on.
- `FillFormEndToEndTest` fills VA form 21-0966 (two pages, 56 stops, whose structure goes up and down the page) with nothing but Next and typing, saves it, and finds every value again; `check-filled.py` finds them in the other readers.
- A form whose author gave it a poor order is gone through in that order, as in other readers; the list of fields and a tap still lead anywhere.
