# ADR 0041: Shapes

Status: accepted, 2026-12-15 (Phase 2 task 7).

## Context

`PLAN.md` asks for rectangles, ellipses, lines, arrows, polygons, polylines and clouds, with a border color, a fill, a width and line endings, drawn by dragging or, for polygons, by tapping their corners.
PDF has an annotation for each: `Square`, `Circle`, `Line`, `Polygon` and `PolyLine`, with `/C` for the border, `/IC` for the fill, `/BS /W` for the width, `/LE` for the ends of a line and `/BE` for a cloudy border.
An arrow is a line whose end is an arrowhead, and a cloud is a polygon with a cloudy border, as other editors write them.
MuPDF synthesizes the appearance of these annotations itself (`pdf-appearance.c`), and every reader draws a saved annotation from that appearance.
While a shape is being drawn, it is drawn by the app on the canvas, before there is an annotation; if the app drew it in its own way, the shape would change when it is let go.

## Decision

- **Tools**: the shape tool is one entry of `AnnotateTool` (ADR 0038), drawing the shape last chosen in its sheet; each shape is an `AnnotatingTool` with its own style in the settings (`ToolKind.Shape`), red and 2 points wide as shipped, the arrow ending in an open arrowhead.
  The sheet offers the shape, the border color, a fill for closed shapes (none as shipped), the width, the line's start and end for lines and connected lines, and the opacity.
- **Drawing**: rectangles, ellipses, lines and arrows are dragged from one corner or end to the other; a tap makes nothing.
  Polygons, connected lines and clouds are drawn by tapping each corner: a closed shape is finished by tapping its first corner again, a connected line by tapping its last corner again, and either by choosing another tool or leaving annotate mode, when it has corners enough.
  Undo takes back the last corner while a shape is being drawn.
  The top bar says what to tap next where the page number was; at a large font, a hint too long for its line takes the name's line too.
- **The look**: `ShapeLook` is a port of the vendored MuPDF's (1.28) appearance code for these annotations (rectangles and ellipses half a border inside their rectangle, ellipses as four Bézier curves, the line endings and their sizes, clouds as MuPDF's arcs along each side), drawn on the canvas through the page's matrix (`drawLook`); the canvas draws a shape being drawn, and a finished one until the page images show it, from the same `AnnotationContent` the engine writes.
  `ShapeMatchTest` in `:app` draws each case through `drawLook` over the engine's own page, renders the saved file with the engine, and requires every pixel to match within a small tolerance or to lie between two neighbors (antialiased edges): a filled see-through rectangle, an ellipse, an arrow with a closed start, connected lines with every ending, a filled polygon and clouds drawn both ways round.
  A change in MuPDF's appearance code, on an update of the vendored release, fails that test until `ShapeLook` follows it.
- **The model**: `AnnotationContent` gets the line's ends (`LineEnding`) and its cloudiness, carried through binder, the edit log (format version 3) and the fake engine; the engine writes `/LE` and `/BE` only where they differ from none, so a plain shape gains no entries.
- **Settings are changed, not set**: the settings are kept by DataStore in the background, so a screen that writes back a copy of what it shows loses a change made before the last one was kept (two style changes in quick succession, a style chosen right after another shape).
  Style changes are functions of the kept style (`AnnotateMode.changeStyle`), and so are reading colors (`ReadingColorsStore.change`), where the same race was found.

## Alternatives considered

- **Drawing shapes the canvas's own way, as Compose draws rectangles and ovals**: the shape would jump when the annotation replaces it, as ellipses, arrowheads and clouds differ visibly.
- **Writing our own appearance streams, as for ink (ADR 0040)**: MuPDF would replace them when it synthesizes the appearance again (moving or restyling, a later task), and every other reader that draws these annotations from their entries would still differ.
- **Arrows and clouds as kinds of their own in the model**: PDF has neither; the shapes would not read back from files other editors wrote.

## Consequences

- On a rotated page, MuPDF's cloud arcs may start at another corner than the canvas assumed; shapes are drawn on unrotated pages in the match test only.
- A setting a screen changes must be changed through a function of the kept value; a new screen that copies values back brings the race back.
- Logs of unsaved edits from the previous format are not replayed (ADR 0037), as for every change of format.

## Tests

- JVM: `ShapeLookTest` (geometry of each shape, ending and cloud), `CanvasShapesTest` (dragging, corners, finishing, undo of a corner), `CanvasDrawingTest`, `EditLogFormatTest`, `SettingsRepositoryTest` (changes made in turn), `ReadingColorsViewModelTest`.
- `DocumentEditingContract`: every shape, its endings and cloud written and read back, on the fake, MuPDF in process and the isolated engine.
- Devices: `ShapeMatchTest`; `ShapeDrawingTest` (dragging a rectangle, a tap making nothing, arrow ends from the sheet, a filled cloud closed on its first corner, connected lines finished and a corner undone, a tool change finishing a polygon, undoing every corner); `AnnotateModeTest` and `ReadingModesTest` with a slow store (changes in quick succession all stay); `BarTitlesTest` (the page in short and the hint on two lines where they do not fit).
