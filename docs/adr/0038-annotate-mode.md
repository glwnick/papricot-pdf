# ADR 0038: Annotate mode

Status: accepted, 2026-12-14 (Phase 2 task 4).

## Context

The engine makes edits with undo and redo (ADR 0035), saves them safely (ADR 0036) and keeps them while unsaved (ADR 0037), but the reader had no way to make one.
`PLAN.md` asks for an annotate mode: one action that turns the viewer's bars into tools, with presets for color, width and opacity, undo, redo and done, while the gestures of reading keep working.
Readers with a stylus want the pen to draw and their fingers to move the document; readers without one draw with a finger.
The page must not move when the mode starts or ends (ADR 0013), and every tool must work with TalkBack and a keyboard.
Later tasks bring text markup (task 5), smoother and faster ink (task 6), shapes (task 7) and the rest; this one sets up the mode they live in, with two drawing tools.

## Decision

- **Entering and leaving**: an "Annotate" button in the viewer's top bar, shown for PDF documents, starts annotate mode through `SignatureConsent.startEditing` (ADR 0036), so a signed document asks first; it also gives up a text selection.
  While annotating, the top bar shows "Done" in place of back, the document's name and page, and undo and redo; Back, "Done" and the system back gesture leave the mode, and Ctrl+Z, Ctrl+Y and Ctrl+Shift+Z undo and redo.
  The bars stay shown while the mode is on, and the mode and its tool survive the activity being recreated.
- **The tool bar** (`ToolBar`): along the bottom edge when the window is narrower than 600 dp, a full-width bar 64 dp high with a hairline above it, like the navigation bar's backdrop (ADR 0013); at 600 dp and wider, a rail floating at the start edge, vertically centered, so the document keeps its full height.
  It holds the tools as one choice (radio buttons), then the current tool's style (a dot in its color and opacity) and a switch for drawing with a stylus only.
  Every button has a label read by TalkBack and shown as a tooltip on a long press or hover, and is reached with the keyboard.
- **The page stays put**: the canvas already keeps a fixed room for the bars (ADR 0013), and annotate mode changes only what the bars show.
  The bottom tool bar covers the canvas's lowest 64 dp; the canvas takes this as a cover at its bottom (`bottomCover`, as for the search bar, ADR 0022), so the document's end can scroll clear of it, and the page scroller ends above it.
  The page scroller and its counter (ADR 0014, ADR 0034) show with the bars elsewhere, but annotate mode's bars stay, so there they show only while the document moves, while the thumb is dragged, and for a moment after: shown with the bars, the counter covered a line at the page's edge for as long as the reader annotated (found taking the 0.3.0 store screenshots, 2026-12-19; `AnnotateModeTest.theScrollerShowsOnlyWhileTheDocumentMoves`).
  Leaving the mode at the very end of a document gives the cover back, and the end moves down to where reading puts it: the page does not move otherwise.
- **Tools**: Pen and Highlighter, both drawing ink annotations (`AnnotationKind.Ink`): the pen 2 pt wide in blue, the highlighter 12 pt wide in yellow at half opacity.
  Each tool's color, width and opacity are chosen in a sheet of presets: eight colors (black, red, orange, yellow, green, blue, purple, pink), four widths a tool (pen 1, 2, 4 and 8 pt; highlighter 8, 12, 16 and 24 pt) and four opacities (25 to 100 %).
  They are kept per tool in the settings (`tool_styles` in `settings.proto`, `Annotating` in `:core:settings`), each field's zero value meaning the shipped value, so a tool this version does not know, or a value out of range, reads as shipped.
- **Who draws** (`CanvasDrawing`): a stylus always draws; a finger and a mouse draw too unless "Stylus only" is on, and then they scroll as when reading; an eraser end draws nothing (until there is an eraser).
  A pointer that does not say what it is counts as a finger: Android 9's `input` command sends such pointers, and so may a touch screen.
  Drawing takes its pointer in the canvas's first pass (`PointerEventPass.Initial`), before text selection, dragging and taps, and tells the canvas's `TouchRecord`, so the document neither moves nor follows links nor takes taps while a stroke is drawn.
  A second finger on a finger's stroke gives the stroke up, and the two fingers scroll and zoom: the reader starts scrolling with one finger down without leaving a mark.
- **A stroke** is drawn as the pointer moves, over the page images, in the reading colors (ADR 0025), and is kept within the page it started on, in the page's points; points closer than a screen pixel to the last one are left out.
  A stroke ends when the pointer lifts, or at `AnnotationContent.MAX_POINTS` points, where the pointer draws nothing more until it lifts.
  A finished stroke becomes one edit (`AddAnnotation`, one step of undo) with the tool's style and the author name, and stays drawn over the page until the page images that show it are drawn (`PageRenderer.awaitView`), so it never flickers.
  `ShownFile` makes edits, undos and redos one at a time in the order they were asked for, so a quick undo never overtakes the stroke before it.
- **Author name**: a setting under "Annotating", blank by default, typed by the reader and never taken from an account or the device; it is trimmed and cut at 100 characters, never inside a character, and a blank name writes none.
  "Stylus only" is in the same section and on the tool bar.

## Alternatives considered

- **A tool bar along the bottom on every window**: simple, but on a tablet in landscape it takes height the document needs, and a hand on the side of a large screen reaches a rail more easily.
- **Shrinking the canvas above the tool bar**: the page would jump by the bar's height whenever the mode starts or ends, which ADR 0013 rules out.
- **One finger scrolls, drawing only with a stylus, always**: most phones have no stylus.
- **A long press to draw, or a draw-then-scroll timer**: slower and surprising; two fingers already scroll in every drawing app.
- **The highlighter as a highlight markup annotation**: markup needs text under it, which task 5 adds; a freehand highlighter is ink, as in other readers.

## Consequences

- Task 6 replaced the drawing of the live stroke with `androidx.ink` (low latency, pressure, smoothing, appearance streams) without changing the mode, the tool bar or the routing (ADR 0040).
- Every later tool is one more entry in `AnnotateTool` with its own icon, label and, if it draws, its own `AnnotatingTool` style (named `DrawingTool` until marks on text joined it, ADR 0039).
- The tool bar's cover makes the last 64 dp of the document scroll clear of it, as the search bar's does.
- What a finger places where it taps (text, a callout, a note, a stamp), Enter and an accessibility service's click place in the middle of the screen, and a click on a passage of text on that passage (`PlacingWithoutTouch`); a second one finishes the text being written.
  Strokes and shapes need a pointer; text is marked without one through "Select text", and redacted through "Find and mark" or by whole pages.
- Tests: `AnnotateModeTest` (the page bounds kept on entering and leaving, a finger stroke as an ink annotation in the tool's style with the author, two fingers scrolling, a finger scrolling and an injected stylus drawing with "Stylus only", a pointer of unknown kind drawing as a finger, undo and redo from the buttons and the keyboard, the style sheet, labels, roles and tooltips, keyboard choice of a tool, Back), `ViewerChromeTest`'s focus order with the new button, `SettingsScreenTest` (the switch and the author dialog), `CanvasDrawingTest`, `AnnotatingViewModelTest`, `SettingsViewModelTest` and `SettingsRepositoryTest` (styles kept field by field) on the JVM, and `AnnotationsKeptEndToEndTest` in `:e2e`, which draws with the pen and the highlighter, has Android kill the app's process in the background and restores the strokes.
