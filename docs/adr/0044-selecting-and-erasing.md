# ADR 0044: Selecting and erasing

Status: accepted, 2026-12-17 (Phase 2 task 10).

## Context

`PLAN.md` asks for annotations to be selected and changed after they are made: moved, resized, recolored, given another opacity, their text written again, deleted, several at once by a lasso, and ink erased whole or only where an eraser touches it, each change one undo step.
Annotations come from the app and from other editors, with or without appearance streams.
MuPDF draws an annotation again from its dictionary when it has no appearance of its own or when one of its values changes, so a change made through the binding loses the look another app drew; for ink the app writes its own appearance, the outline of the brush (ADR 0040), which MuPDF does not know how to draw again.
MuPDF sets an annotation's `/Rect` around the shape it is given by the `/RD` it has at that moment, and raises `/RD` of a square or circle to half its border when it draws it, without moving `/Rect`: a square without `/RD` lost half a border on every side each time it was written.

## Decision

- **Edits**: four `DocumentEdit`s, each one named journal operation (ADR 0035): `DeleteAnnotations`, `MoveAnnotations` (a `Placement`, from one box to another, which moves and stretches), `RestyleAnnotations` (a color, an opacity or both) and `EraseInk` (a path and a radius).
  Each names at most 1000 annotations of one page; an eraser's path has at most 10,000 points and a radius of at most 200 points.
  A placement goes between finite boxes that are not inside out, and a box with width or height keeps it.
  Every edit is checked before its operation begins, so a refused one changes nothing.
  They are carried through binder (`AnnotationsEditParcel`), the edit log (format version 6, ADR 0037) and the fake engine.
- **What may change**: marks on text never move (their places are the text's); everything else moves; everything but notes resizes; the twelve kinds the app makes are restyled.
  A note moves by its corner and keeps its size, as MuPDF draws it the same size wherever it is (ADR 0043), and its replies move and are restyled with it.
- **Moving and resizing**: `Placement` maps every point of an annotation, its rectangle, ink, vertices, line and callout; borders keep their width, and a side with no size moves rather than stretching.
  Stamps, carets, attachments and other kinds the app does not draw, and text boxes that are only moved, are moved in their dictionary (`/Rect`, `/CL`), keeping their appearance; the rest are written again through `PageAnnotations.write`, a resized text box keeping the size it is given.
  Squares and circles get an `/RD` of at least half their border before their rectangle is set (`keepBorderInside`).
- **Ink keeps its outline**: `InkOutlines` reads the outline back from the appearance stream the app wrote, only when it is exactly as `InkAppearance` writes it (an identity or missing `/Matrix`, `/BBox` equal to `/Rect`, one color and filled shapes); moved, resized or recolored ink is drawn from the outline placed anew, and erased ink from what `OutlineCut` leaves of it (`Path.op` difference with the eraser's reach).
  Ink of other apps is drawn again by MuPDF from its lines.
- **Erasing**: `InkErasing` cuts each line of ink where the eraser's reach starts and ends, stepping a quarter point along the line and halving ten times to find each edge; ink left with no line is deleted in the same operation.
  The eraser reaches a stroke's ink, not only its line: its radius plus half the stroke's width (`InkErasing.reachOf`), in whole and in part alike.
  An eraser that reaches no ink is no edit: the engine returns a result without changes and makes no step, and the app sends none.
  The eraser is a tool of annotate mode (`AnnotateTool.Eraser`, `ToolKind.Eraser`, 12 points wide as shipped) that takes whole strokes, as most readers do, or only where it touches (`erasePartly` in the settings); the other end of a stylus erases with it whatever the tool.
- **Selecting**: the select tool (`AnnotateTool.Select`) takes the annotation drawn on top under a tap, by what it draws rather than its bounds (`AnnotationPicking`, `AnnotationReach`): a tap inside an empty square or between the lines of a drawing takes nothing.
  A drag from where there is nothing draws a lasso, which takes those whose middle it rounds; replies are never taken on their own.
  A selection shows a frame with eight handles when it resizes; inside a box too small for its handles to keep apart, a pointer moves it, and only the corners resize it.
  While a frame is dragged, the annotations are drawn where they go, and after the edit until the pages show them there (`MovedAnnotations`).
- **The menu** (`AnnotationMenu`) floats above the frame, or below it when the bars leave no room, and hides while the frame is dragged: color and opacity (a sheet of the tools' presets, each choice one step), Edit text for a text box (`NoteTextDialog`), Open for a note, and Delete; the Delete and Backspace keys delete too.
- **A page read on demand**: a tap, a lasso or a whole-stroke erase decides what it takes from the page's annotations as they are once read (`DocumentNotes.annotationsNow`), which may be after the pointer lifted, as the visible pages are read a moment after the view settles.

## Alternatives considered

- **Moving every annotation through the binding**: other apps' stamps and text boxes would lose their look.
- **A transform in `/AP`'s `/Matrix` to move ink**: MuPDF fits an appearance into `/Rect` by its own rule, and readers differ in how they apply a matrix; writing the outline placed anew is exact everywhere.
- **Erasing ink as a mask over it**: the lines would stay in the file, found by search tools and other readers' selection, and an eraser would not make a stroke smaller.
- **Selecting by bounds**: a large empty rectangle would cover what lies inside it.
- **Taking a tap from the annotations read so far**: right after a page comes on screen, a tap or an eraser found nothing.

## Consequences

- An erased or resized stroke of the app's ink still looks as drawn; another app's ink is drawn by MuPDF's rule after any change.
- Logs of unsaved edits from the previous format are not replayed (ADR 0037).
- A file's square or circle that is resized gains an `/RD` if it had none.

## Tests

- JVM: `PlacementTest`, `InkErasingTest`, `AnnotationPickingTest`, `EditLogFormatTest`, `EditReplayTest`, `SettingsRepositoryTest`.
- `AnnotationChangesContract`: every kind moved, shapes resized with their borders kept, a note moved at its size, marks on text kept in place, restyling, several deleted and restored as one, an eraser that splits a stroke, one that cuts a thick stroke by its edge and one that misses (no step), a text box resized to a box larger than its text, on the fake, MuPDF in process and the isolated engine; `InkOutlineChangesTest` checks the pixels of ink moved, recolored, resized and erased.
- Devices: `SelectAndEraseTest` (a tap, a tap on empty paper, a move and its undo, a resize by a corner, a lasso deleted as one step, the Delete key, a color and its undo, a text box written again, the eraser whole and in part, and a stylus's eraser end with the pen).
