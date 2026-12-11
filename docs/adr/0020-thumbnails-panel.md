# ADR 0020: The thumbnails panel

Status: accepted, 2026-12-03 (Phase 1 item 14).

## Context

Phase 1 item 14 asks for a grid of page thumbnails that opens at the current page and jumps on a tap: a bottom sheet on phones, a side panel on tablets (`docs/design.md` section 2.2).
It must never delay rendering of the page on screen, and flinging through 1,000 thumbnails must stay within the scroll benchmark's baseline.

## Decision

- **The page renderer renders thumbnails too**, rather than a second renderer beside it, so one place knows what is on screen, what may run, and how much memory is used.
  `PageRenderer.updateThumbnails` takes the thumbnails the panel wants; they come after everything the document's own view wants.
  While a page on screen still waits for its image, no thumbnail starts, and the ones being rendered are cancelled, so they never hold one of the four render slots.
- **One memory budget**: thumbnails live in the same `PageImageCache` (`PageImageKey.thumbnail`), least recently used out first.
  The thumbnails wanted now take their share of the budget, at most a quarter, before pages planned ahead do; otherwise a zoomed-in page would leave them none.
- **A separate generation counter** (`thumbnailGeneration`), so an arriving thumbnail redraws the panel and not the document behind it.
- **A page without its own image yet draws its thumbnail**, if there is one, stretched, instead of blank paper: after a tap in the panel the page is there at once and then sharpens.
  TalkBack and the benchmarks still count the page as loading until its own image is there.
- **Which thumbnails**: the ones on screen first, then as many beyond them in the direction the reader scrolls, then half as many behind (`ThumbnailPlanner`, plain Kotlin).
  Each is rendered at exactly the size it is drawn, fitted into a box of one shape for every page, so every row has the same height and any page of a long document is found without measuring the ones before it.
- **The grid follows the document's reading direction**, not the app's language, as two pages side by side do (ADR 0015).
- **Where it shows**: by window width, under 600 dp a modal bottom sheet that opens half way (it can be pulled up), from 600 dp a side sheet over the document, from 840 dp a panel of 360 dp beside the document, which stays open while reading and follows the reader.
  The side sheet and the panel sit at the end edge, where Material puts side sheets.
  Over the document a tap on a page closes the panel; beside it, the panel stays.
  The panel beside the document comes and goes without an animation, since each step of one would lay out every page again.
- **The current page** has a frame that keeps a gap to its paper, as the dark theme's light primary does not stand out from white; both pages are framed when two are side by side.
- **The page the reader went to is the current page until they move the document** (`DocumentCanvasState.goTo`).
  Where several pages fit on the screen, such as slides on a phone, the page across its middle is not the one at the top, so tapping page 5 marked page 6; near the end of the document it marked the last page.
  It stays so when the document is laid out again or the screen is recreated; a document closed and opened again counts by the middle of the screen.
- **The panel never changes how pages are laid out**: without a choice by the reader, the default (ADR 0015) goes by the window.
  Going by the canvas, the panel turned two pages into one on squarer tablets and lost the zoom and the place on the page, twice.
- **The document's keys work in the panel beside it** too, and after it closes.
- **The bottom sheet's grid reaches the bottom of the screen**, under the navigation bar, and leaves the bar's room after its last row.
- **The middle of two pages belongs to the first** (`DocumentLayout.pageAt`).
  Before, the page the reader was on depended on a rounded pixel: going to page 150 showed "Page 151" on some screen widths.
- **Images are freed as they leave the cache** (`ImageFactory.free`), not by the garbage collector.
  See "Found while measuring".
- **The way in** is "Page thumbnails" in the bar's menu, and the side panels close with a "Close" button: both are text, so no new icon is needed.

## Alternatives considered

- `PagePreviews` (the page scroller's bubble): it renders one page at a time and keeps eight, which suits a drag, not a grid; and its renders compete with the page on screen.
- Storing thumbnails on disk: they take a few milliseconds each to render, and the fewer copies of a document's content are stored, the better.
- Material's adaptive pane scaffolds: a new dependency for a row with two children.

## Found while measuring

The first version missed its target on the phone emulator: a tenth of the frames took 18 ms, though the app's own work took under 2 ms.
The traces showed why: a garbage collection freed 66 thumbnails at once, which held the graphics allocator for about 30 ms, and after that one late frame the rest of the fling waited for a free buffer in every frame.
`PageImageCache` now hands each image it drops to `ImageFactory.free`, which recycles the bitmap.
What the render thread still draws keeps its own reference to the pixels, and the canvas and the grid ask the cache for an image each time they draw, so a freed one is never drawn.
This frees the document's own pages at once too, and the page scroller's previews (`PagePreviews`).
An image finished as its render is cancelled is freed as well (`ImageFactory.createFrom`): `withContext` loses its result then, so it is kept outside.
When Android asks a hidden app for memory, the thumbnails on screen stay, as the pages on screen do.

## Consequences

- An image from `PageImageCache` must never be kept beyond the drawing it was asked for.
- The panel lays out the document again when it opens or closes beside it; the reader's place is kept as in any change of size.

Frame times of the same flings through the 1,000-page document, in milliseconds of CPU time (`ThumbnailsBenchmark`, `ScrollBenchmark`, 2026-12-03):

| | Phone P50 | Phone P90 | Phone P99 | Android 9 P50 | Android 9 P90 | Android 9 P99 |
|---|---|---|---|---|---|---|
| Document, stored baseline | 2.0 | 3.5 | - | 5.4 | 11.5 | - |
| Document, now | 1.9 | 2.8 | 13.8 | 5.4 | 9.6 | 22.1 |
| Thumbnails, images left to the garbage collector | 2.0 | 18.0 | 33.3 | 6.0 | 6.8 | 8.4 |
| Thumbnails, now | 1.7 | 2.3 | 2.9 | 6.0 | 6.8 | 8.4 |

On Android 9 the median is 11% above the document's baseline, within the benchmark's tolerance of 30%; the slow frames are well below it.

## Verification

- `PageRendererTest`: no thumbnail starts while a page on screen waits, running ones are cancelled for it, their share of the budget, a damaged page a thumbnail finds first, images freed on cancelling, and the thumbnails on screen kept when memory is trimmed; `PagePreviewsTest`: every preview is freed.
- `DocumentCanvasStateTest`: the page gone to stays the current one until the reader moves, also in a new layout.
- `ThumbnailPlannerTest`: which thumbnails are rendered, in which order and at which size; `PageImageCacheTest`: every dropped image is handed over once; `DocumentLayoutTest`: the middle of two pages.
- `ThumbnailsPanelTest` on devices, in each of the three places: opens around the current page, a tap goes to the page, closing by button, back and a tap beside it, following the reader, right to left, a damaged page, the same place and zoom with the panel open and closed on a square window, the document's keys in the panel and after it, and the sheet's grid reaching the bottom.
- `ThumbnailsBenchmark.flingThroughThumbnails`, gated against its own baselines and, on real devices, the jank target.
- Screenshots: light, dark, 200% text, right to left, landscape, tablet in both orientations, foldable, Android 9.
