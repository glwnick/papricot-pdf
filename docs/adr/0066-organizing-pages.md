# ADR 0066: Organizing pages, and the bar that leads to every mode

Status: accepted, 2026-12-26.

## Context

The engine changes pages (`docs/adr/0064-page-changes.md`) and the viewer follows them (`docs/adr/0065-following-pages.md`), but nothing on screen asked for it.
`PLAN.md` section 6 wants a way into Read, Annotate, Fill & Sign, Edit and Organize, and a grid of the pages to select, drag, turn, copy and delete.
The top bar had buttons for annotating and, in forms, for filling in; a third left no room for the document's name on a phone, and in a document without fields Fill & Sign was only in the menu.

## Decision

- **A bar along the bottom leads to the modes while reading** (`ModeBar`), on windows narrower than 600 dp: Annotate, Fill & Sign and Organize, each an icon over its label.
  Reading is what the bar is shown in, so it has no item of its own; "Done" in a mode's top bar leads back.
  Modes are listed only once they exist, and only for a PDF.
  Wider windows have the same modes as buttons in the top bar, where the names of documents still fit, as annotate mode has its tools at the side there.
- **It floats and hides with the other bars** (ADR 0013).
  It is a cover the end of the document scrolls clear of, which stays the same while the bars are hidden, so nothing moves as they come and go.
- **Labels are shown only if all of them fit on one line**; at a large font the bar has icons alone, with their labels as tooltips and for TalkBack, rather than labels cut short.
- **Organize mode covers the document with a grid of its pages** (`Organizer`).
  The document stays as it is behind it, not drawn, focused or read aloud, so leaving the mode shows the page the reader was on at once, wherever it went.
- **A tap selects a page, and holding one drags it**, or with a mouse, moving it.
  A page that is selected takes the others selected with it, wherever they are; they arrive side by side in the order they had.
  A line between two pages shows where they go, and nothing else moves meanwhile: pages making room would have to be laid out again for every place passed, and with several pages dragged it would not be clear which go where.
  Near the top or bottom the pages scroll, the faster the nearer the edge.
- **Everything works without dragging.**
  The bar at the bottom moves the pages selected before or after a page the reader names, turns, copies and deletes them.
  TalkBack has "Move before page 3" and "Move after page 5" on each page, and on pages not selected, moving the selected ones before or after it; what was done is said, as only the eye sees it otherwise.
  A keyboard has Ctrl+A, Ctrl+D, Delete, Ctrl+Z, Ctrl+Y and Escape.
- **Pages are selected by their ids** (`PageSelection`), so a page stays selected wherever it goes, and copies are selected once they are made, as they are what is moved next.
- **Deleting asks nothing and offers Undo**, as other deletions in the app; one page always stays.
  A signed document asks before the mode opens, as any change of its pages breaks its signatures (ADR 0065).

## Alternatives considered

- **Pages that make room while one is dragged**: familiar from home screens, but see above; a benchmark on a document of 1,000 pages would pay for laying out the grid at every step.
- **A selection mode started by a long press**, with a tap going to the page: the thumbnails panel already goes to pages, and a mode for organizing is easier to use if a tap does what the mode is for.
- **The mode bar on every window**: a bar along the bottom of a tablet is far from the hands and takes height from the page.
- **Material's navigation bar**: it says where one is in an app; these are commands that start something.

## Tests

`OrganizeDragTest` (where pages go, scrolling at the edges, the selection), `OrganizePagesTest` on devices (each action by touch, mouse, keyboard and TalkBack's actions, on a phone and a tablet, right to left, with accessibility checks), `OrganizePagesEndToEndTest` (reorders, turns, deletes and saves, checked by qpdf and Poppler, and the app stopped with changes unsaved), and `OrganizeBenchmark` (dragging through 1,000 pages).
