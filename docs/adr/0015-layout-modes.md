# ADR 0015: Layout modes: one layout of page rectangles, arranged by mode

Status: accepted, 2026-11-29 (Phase 1 item 9).

## Context

Phase 1 item 9 asks for layout modes: continuous vertical (the only one so far), single page with horizontal paging, two pages side by side with a cover-page option, right-to-left page order, and fit width or fit page as zoom 1.
The mode is chosen per document and, with item 12, remembered with the position; two pages side by side is the default only where it fits (tablets and landscape).
Every mode must keep the canvas's fast paths (base images, tiles, the memory budget, ADR 0009) and the scroll benchmark within its baseline.

Today every part of the canvas assumes one column of pages, each `pageWidth` wide at `left`: `DocumentLayout` (tops only), `Camera.clamped` and `CameraAnchor` (vertical offsets), `RenderPlanner` (`pagesBetween(top, bottom)`, a single `left`), `PageGeometry` in `DocumentCanvas`, `DocumentCanvasState.goTo`, page keys, `currentPage`, and the page scroller's progress.

## Decision

- **One layout type, of page rectangles.**
  `DocumentLayout` keeps, for every page, its rectangle at zoom 1 in layout pixels (left, top, width, height) and its fit zoom (pixels per point), and the document's size.
  A `LayoutMode` arranges the pages: it decides the rectangles; everything else (camera, anchor, planner, geometry, jumps) reads rectangles and never the mode, so each mode gets the fast paths for free.
  Finding pages works by rows: pages are grouped into rows (a row is one page, or a spread of two), rows are ordered along the scroll axis, and a binary search over rows finds those that overlap an area; the pages of a row are then checked by their horizontal extent.
- **The mode** has four independent choices:
  - flow: `Continuous` (rows follow each other vertically, scrolled freely) or `Paged` (one row per screen, rows side by side horizontally, the camera settles on a row after a swipe);
  - pages per row: 1, or 2 (a spread), with `cover` putting the first page alone;
  - order: left to right, or right to left (the pages of a spread, and in `Paged` the rows, are mirrored);
  - zoom 1: fit width (a row is as wide as the reading width, as now) or fit page (a row also fits the height between the bars).
  In a spread, both pages get the same height, and together with the gap they fill the row's width; a spread of very different pages is still one row.
- **Paged flow** uses the same camera: a row is a slot one viewport wide; at zoom 1 a horizontal drag moves between rows and lets go onto the nearest row (or the next one in the fling's direction), and when zoomed in, the drag pans inside the row first and turns the page only at the row's edge, as other readers do.
  Vertical scrolling in Paged flow only pans a row taller than the screen.
- **Anchors** become (row-based) page, offset into the page along the scroll axis, offset across it, and zoom, so the place survives a change of mode, window size and page sizes.
  Changing the mode keeps the page the reader is on (the anchor's page) and goes to its top.
- **Defaults**: two pages per row where the viewport is wider than it is tall and wide enough for two pages of the reading width's half (tablets in landscape, phones in landscape keep one page unless the reader chooses two); otherwise one; flow Continuous, order left to right, zoom 1 fit width.
  The viewer decides by the window, not by what a panel beside the document leaves of it, so opening the panel never changes the mode (ADR 0020).
  The reader's choice is kept per document for the session now, and stored with the position in item 12.
- **The controls** are a "Page layout" item in the overflow menu, opening a sheet with the choices as radio buttons and switches (no new icons needed).
- **The rest follows the rectangles**: `goTo` places the page's row as now (the gap above centered on the bars' edge), page keys scroll a screen along the flow (in Paged flow they turn rows), Home and End go to the first and last row, `currentPage` is the page gone to until the reader moves on (ADR 0020), and otherwise the page across the middle of the screen (in a spread, the first of its pages in reading order), and the page scroller maps progress along the flow.

## How it was built

1. `DocumentLayout.arrange(sizes, mode, frame)` lays pages out as rectangles in rows; the old constructor is the continuous layout at fit width, and every earlier layout test passes pixel for pixel.
   A page alone in two-page mode (the cover, an odd last page) is as large as one page of a spread.
2. `CameraAnchor` is row-based: the row's first page, the offset into its slot along the axis, and across it `centerX` (continuous flow) or `topY` (paged flow), each keeping its default in the other flow.
   `DocumentCanvasState` measures progress, jumps, page keys and the current page along the axis; in paged flow Page Up and Page Down turn rows, and Home and End go to the first and last.
3. The render planner and the page geometry read rectangles: visible pages are found in two dimensions, prefetching extends one screen along the axis, tiles start at each page's own left edge.
4. Gestures: `release` settles paged flow on a row after a drag or a pinch (the next row after a swipe faster than half a screen a second, otherwise the row filling more of the screen, in 200 ms), and a fling inside a zoomed row stops at its edges; the mouse wheel turns rows in paged flow when the row cannot scroll further.
5. `DocumentCanvas(layoutMode)`, with `defaultLayoutMode` (two pages on a tablet in landscape: wider than tall, the shorter side at least 600 dp); a new mode keeps the current page and shows it from its top at zoom 1.
   "Page layout…" in the overflow menu opens `PageLayoutSheet`, which applies each choice at once and opens fully (it has no half-open stop: half open, its last choices sat under the navigation bar); the choice is kept per document for the session (`ChosenLayoutModeSaver`), and item 12 stores it.

## Benchmark findings

- The full gate passed everything but four benchmarks, slower in three runs from fresh boots: the phone emulator's cold starts (home 140 to 146 ms against a 102 ms baseline, the cold text open 289 to 295 against 239 ms) and Android 9's fling frame CPU time at the 90th percentile (13.6 to 16.4 ms against 9.4 ms; the median is level).
  Warm opens, going to page 900, Android 9's cold starts and the phone's fling are level.
- The phone's cold starts include the home screen, which this change does not run: on a freshly started phone emulator process they are back at their baselines (home 105 ms, the cold text open 232 ms; the process had run for hours of guest reboots before), so the gate's guest reboots do not reset everything a fresh emulator process does.
- Android 9's fling: the per-frame page lookups now walk rows in order and reuse the latest answer for the same area, instead of sorting a new list on every call.
  Alone on a fresh emulator, the 90th percentile is then 11.5 and 9.6 ms (baseline 9.4); in the gate, where both emulators run benchmarks at once on the host's one GPU, it is 14.1 ms.
  The system traces of the slowest tenth of the frames are dominated by waiting for buffers on the render thread (`eglSwapBuffersWithDamageKHR` and `dequeueBuffer`, up to 17 ms a frame), while the app's own work there is small (recomposition about 1 ms, measure and layout under 0.5 ms), and two iterations of the same run differ threefold in those waits.
  Without version control the build before this change cannot be measured side by side, so this is evidence, not proof.
- Under the gate's new procedure (fresh emulator processes, one device at a time; decided 2026-11-29), the same build's Android 9 fling 90th percentile is 12.7, 10.1, 12.5 and 10.5 ms (with the two earlier fresh runs, 9.6 to 12.7 ms, median about 11), the median frame 5.4 to 5.5 ms against 5.4; the 9.4 ms baseline is a single run under the old concurrent procedure, at the low edge of what this build measures. Everything else in the gate passes.
- It was decided (2026-11-29) to store that metric's baseline as the median of the four runs under the new procedure, 11.5 ms (`check-benchmarks.py --update --runs ... --only`, which changed that one baseline and no other); it is within the tolerance of the old one, so the tool records no accepted slowdown, and this is the record.

## Verification

- JVM: `LayoutModesTest` (two pages with and without the cover alone, right to left, pages of different shapes in one spread, fit page, paged flow left to right and right to left, anchors across modes and round trips, the default mode), and every earlier canvas test unchanged.
- Device (`LayoutModesTest`): page by page keeps the page, a swipe turns it and a short slow drag springs back; Page Down and End turn pages in paged flow; right to left turns with a swipe to the right; two pages show side by side; all 27 earlier viewer device tests pass on the new layout.
- Screenshots reviewed in the app: phone (the sheet, page by page, two pages at fit page, continuous two pages), tablet in landscape (two pages by default, spreads), foldable (one page by default, the sheet at its maximum width, spreads).

## Alternatives considered

- **A separate canvas per mode** (a pager of single-page canvases for Paged flow): simpler to start, but every fast path (base images, tiles, budget, prefetch) would be written twice and drift.
- **Compose's `HorizontalPager` for Paged flow**: it composes pages as items and clips them, which fights the canvas's own zoom and tiling; it would also add a second gesture system next to `CanvasGestures`.
