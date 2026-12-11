# ADR 0016: Smart zoom from text blocks, and zoom commands

Status: accepted, 2026-11-29 (Phase 1 item 10).

## Context

Phase 1 item 10 asks for a double tap that zooms to the column or paragraph under the finger, from the engine's text blocks (an engine API addition), falling back to the current 250%, and for menu and keyboard commands: fit width, fit page, zoom in and out, Ctrl with plus and minus.
Today a double tap zooms to 250% around the finger, or back to zoom 1 when zoomed in (`DocumentCanvasState.toggleZoom`).

## Decision

- **Engine API**: `DocumentSession.textBlocks(page): List<Rect>`, the bounding boxes of the page's text blocks (MuPDF's structured text blocks: paragraphs or columns of lines), in points from the page's top left like links and search hits, in reading order.
  Since 2026-12-07 it is `areas(page, PageAreaKind.TextBlocks)`, one call for several kinds of areas (ADR 0025).
  A damaged page is `DocumentDamagedException` like `text`; a page without text has none.
  Over binder, four floats per block, with a size bound like the page labels reply.
- **Target choice** (plain Kotlin, JVM-tested): the block under the finger, widened to its column (the blocks that overlap it horizontally by most of their width); zoom so the column fills the screen's width less the page margin, and center it, keeping the tapped line where the finger is.
  If there is no block under the finger, or the column is nearly as wide as the page (zooming would gain less than about 20%), it falls back to 250% around the finger.
  When already zoomed in, a double tap goes back to zoom 1, as now.
  Blocks are read when needed and kept for the last few pages, so a second double tap on the same page answers at once; the zoom starts when they arrive (a few milliseconds), and never waits more than a frame or two before falling back.
  The engine cannot be interrupted while it reads a page's text, so reading runs apart from the gesture: after 150 ms the zoom goes on without the blocks, which are there for the next double tap.
- **Commands**: the overflow menu gets "Zoom in" and "Zoom out" (steps of 1.25 around the middle of the space between the bars, within the zoom limits), which leave the menu open so they can be repeated; "Fit width" and "Fit page" are the page layout sheet's zoom choices (ADR 0015) and also reset the zoom to 1.
  Keys: Ctrl with plus (or equals) and minus zoom in and out, Ctrl with 0 goes back to zoom 1; they work wherever page keys work (`documentKeys`).

## Plan of work

Status, 2026-11-29: steps 1 to 3 are done. `textBlocks` passes the contract on the fake, on MuPDF in process and in the isolated engine (MuPDF needs the structured text options `segment,paragraph-break`; without segmenting it can join lines at the same height across columns; its boxes start at the font's ascender, y 51.25 on the two-column fixture, where Poppler says 54.8); `SmartZoom.columnAt` with `SmartZoomTest` (overlap is measured against the wider block, so a heading across two columns joins neither); `DocumentCanvasState.animateCamera` replaces `toggleZoom`, with `doubleTap`, `zoomStep` and `resetZoom` in `ZoomCommands.kt`, `TextBlocks` caching the last 8 pages; Ctrl keys in `documentKeys`; "Zoom in" and "Zoom out" in the overflow menu. Step 4: `SmartZoomTest` (device) passes; screenshots reviewed.


1. Engine API, MuPDF (`StructuredText.getBlocks`), binder reply with a size bound, fake (one block per text run), contract cases on `smoke.pdf` and on a two-column fixture.
2. `SmartZoom` target choice with JVM tests (single column falls back; two columns zoom to the tapped one; no text falls back; the tapped line stays under the finger).
3. Canvas: double tap uses it (blocks cached per page); zoom in, out and reset with animation; keys; menu items.
4. Device test on a two-column document; screenshots; docs; one full gate.

## Verification

- Engine contract: `textBlocksCoverTheTextOfEachPage` (`smoke.pdf`) and `textBlocksFollowColumns` (`two-columns.pdf`, written by `tools/fixtures/make_two_columns.py`), on the fake, MuPDF in process and the isolated engine.
- JVM: `SmartZoomTest` (columns, a footnote joining its column, a tap between lines or beside a short line, a heading across both columns, no text).
- Device (`SmartZoomTest`): a double tap on the left column of the two-column page fits the column's text to the screen less its margins, and a second one goes back to the whole page; a double tap away from text zooms to 250%; Ctrl with equals zooms in a step, Ctrl with 0 goes back, and "Zoom in" in the menu zooms a step.
  Measuring a page wider than the screen needs its unclipped position and the canvas's scroll range: semantics bounds are clipped to the screen, and the page node to one screen beyond it.
- Screenshots: the menu with its four items, and zooming in from it, on the phone.

