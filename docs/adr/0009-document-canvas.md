# ADR 0009: Document canvas: one zoomable column, base images and sharp tiles

Status: accepted, 2026-11-27.

## Context

The Phase 0 viewer showed page 1 as one bitmap.
Reading needs the whole document: continuous scrolling, flinging, pinch and double-tap zoom, sharp text at any zoom, and memory that stays bounded however long the document is (`PLAN.md` sections 2.1, 5.3 and 7).
The engine fast path (ADR 0008) renders tiles in parallel and replays each page's display list, so the viewer can ask for many small images at once.
The app must be genuinely fast: something meaningful must appear at once and then sharpen, and scrolling must not stutter.

## Decision

- **One column, one coordinate space.**
  `DocumentLayout` places every page in a single column at zoom 1, in whole pixels.
  Every page is as wide as the layout width (the screen width minus margins, at most the 840 dp reading width), so a document that mixes page sizes reads at the width of the screen; heights keep each page's aspect ratio.
  Positions are doubles and longs, because a 5,000-page document zoomed in is more pixels tall than a float counts exactly.
  Pages taller than 200 times their width are cut off in the layout, so an absurd page size in a file cannot make the document billions of pixels tall.
- **Exact page sizes up front.**
  The engine API gained `DocumentSession.pageSizes(first, count)`, up to 1,024 pages per call in one pass under the document lock, with null for a page too damaged to load.
  Reading all 1,000 sizes of the benchmark document takes 6.4 ms through the isolated engine.
  The document is shown once the first 64 sizes are read (far more pages than any screen holds at zoom 1), with the others estimated as the size of the last page read; the rest are read as soon as the first view is drawn, so they never delay it, and the layout is exact moments later, keeping the same part of the document on screen.
  The corpus test checks on every file that `pageSizes` agrees with `pageSize`.
- **Camera.**
  `Camera` is the zoom (1 to 16 times the layout) and the scroll offset; it clamps to the document and centers a document narrower than the screen.
  A `CameraAnchor` (page, offset into its slot, horizontal center, zoom) describes the view without the layout, so rotation, a new width, newly read page sizes and recreation keep the reader's place; it is the only saved state.
- **Base images and sharp tiles.**
  Every page has a base image: the whole page at the zoom that makes it exactly the layout width, which is pixel for pixel what zoom 1 shows (`DocumentLayout.fitZoom` makes sure rounding never adds a column).
  It is capped at 4 megapixels, so a tablet-width or huge page gets a coarser base.
  When the zoom on screen differs from the base by more than 1%, the visible part of the page is rendered as 512-pixel tiles at exactly the zoom on screen.
  While a pinch or zoom animation changes the zoom, no tiles are requested: the base and earlier tiles are scaled, and sharp tiles follow when the zoom settles.
  After an edit, an image that changed in a small part has only that part rendered again and drawn over it (ADR 0048).
- **Planning and priorities.**
  `RenderPlanner` turns the view into an ordered plan: base images of visible pages (nearest the middle first), then visible tiles (nearest the middle first), then base images of up to four pages within one screen ahead (in the scroll direction first), then tiles within half a screen around the view.
  `PageRenderer` runs the newest plan: at most four renders in flight, renders the plan no longer has are cancelled at once (MuPDF stops through its cookie), and nothing beyond the visible pages is requested if it would not fit the memory budget.
  While a visible page is still waiting for its base image, nothing planned ahead starts, so the pages on screen have the engine to themselves.
  The canvas knows its size while composing, so the first frame already asks for the visible pages.
- **Memory.**
  `PageImageCache` keeps rendered images by least recent use within 40% of the app's memory class (`PLAN.md` section 7), and never evicts what the current view needs.
  When Android asks the app to trim memory, everything but the visible pages is dropped; in the background, everything.
  While the app is hidden, nothing is rendered again after that until it is shown, or the memory would be taken right back.
  Pages ahead are rendered again only once the reader moves on to other pages (ADR 0033).
- **Hardware bitmaps.**
  Images are made on a background thread as `HARDWARE` bitmaps: the pixels are uploaded to the GPU there and the CPU copy is freed.
  A software bitmap would be uploaded by the render thread the first time it is drawn, which measured up to 11 ms for a phone-width page in the middle of a fling, and would keep both copies in memory.
- **Drawing.**
  Only the pages on screen are composed.
  Each is a layout child clipped to the screen extended by one screen in every direction, so a page zoomed far in never becomes a huge layout node, while at zoom 1 scrolling only moves the children and draws nothing again.
  A page draws its base image, then tiles at other zooms, then the sharp tiles; images drawn pixel for pixel skip filtering, and the white paper is filled only while no image covers the page (rendered images are opaque).
  Paper keeps its square corners and 2 dp shadow (docs/design.md section 3.3).
  The window background is removed once the app's own screens cover it.
- **Gestures and accessibility.**
  Drag and fling (spline decay, as Android's own scrolling), pinch zoom around the fingers' center that keeps the page under the fingers, double tap to zoom to 250% and back, mouse wheel and Ctrl with the wheel to zoom.
  The canvas exposes its scroll range and a scroll action, so TalkBack and switch access can scroll; each page on screen says "Page 3 of 10", "Loading page 3…" or that it is damaged.
  The header shows the page across the middle of the screen.

## Alternatives considered

- **`LazyColumn` of pages.** Rejected, as `PLAN.md` section 5.3 already decided: zoom must apply to the whole document in one coordinate space, with horizontal panning, and a lazy list scales each item on its own.
- **Only tiles, no base images.** A view at zoom 1 would need about nine tile renders instead of one, and zooming would show blank paper until tiles arrive.
- **Low-resolution base images (a quarter of the width).** Every page at zoom 1 would then need tiles too, doubling the work for the most common view.
- **Estimated page sizes for every document, corrected while scrolling.** Unnecessary at 6.4 ms per thousand pages, and it makes the document's length and positions wrong for a moment; kept only for documents beyond 1,024 pages.
- **Reusing bitmaps from a pool in the app.** A bitmap the render thread may still be drawing must not be overwritten; hardware bitmaps need no CPU copy to reuse in the first place.

## Verification

- JVM tests: layout (exact widths for awkward page sizes, cut-off pages, page lookups), camera (clamping, zoom around the focus, anchors across layouts, exact offsets 5,000 pages deep), planner (no tiles at zoom 1, complete tile coverage of the screen when zoomed, priorities, capped base images), cache (eviction order, kept images), renderer (at most four in flight, cancelled renders after a fling, damaged pages, the budget while scrolling a whole document, trimming, engine death, closing) and the ViewModel (sizes of a 2,500-page document, unloadable pages).
- Device tests (`DocumentCanvasTest`, Android 9 and 17): drawn pages checked by their pixels while scrolling and after a fling, pinch zoom rendering tiles at exactly three times the zoom, double tap in and out, scrolling through the accessibility action, the place kept across recreation, the memory budget while scrolling and memory given back in the background, and damaged pages.
- End-to-end tests open a PDF from the picker and from the Files app and check page 1's pixels, as before.
- Screens reviewed on the emulators with a document of mixed page sizes, the 1,000-page benchmark document and a 10,000-page corpus file: phone light and dark, 200% font, right to left, tablet in both orientations, Android 9 light and dark; zoomed text checked for seams between tiles.

## Findings

- **Jank on the emulators is decided by their software rendering.**
  The emulators draw with SwiftShader on the host CPU; their GPU fences complete about 14 ms after each frame is issued, whatever is drawn, also with the host GPU.
  Scrolling the system Settings app there misses 18% of frame deadlines; the canvas missed 11 to 14%.
  The canvas's own work per frame while flinging is 1.9 ms on the UI thread and 0.4 ms on the render thread at the median (4.8 and 3.9 ms at most), well inside a 16.7 ms frame.
  Macrobenchmark's frame CPU time there (9.5 ms at the median on the phone emulator, 12.4 ms on Android 9) includes the render thread waiting for that software rendering, so it is not the app's own cost; it is steady between runs (at most 13% apart) and still shows regressions, while frame overrun swung from -0.7 to 9.9 ms at the 99th percentile across three identical runs.
  So the scroll benchmark gates the frame CPU time against baselines on the emulators, and the jank target (under 1% of frames late, `frameOverrunMs` P99 at most 0) is checked only on real devices (`realDeviceTargets` in `benchmark/baselines.json`), such as the phones of the Phase 1 checkpoint.
  Update, 2026-11-29: the emulators now render with the host GPU (ADR 0007), and the fling's frame CPU time fell to 2.0 ms at the median on the phone emulator (5.4 ms on Android 9); the jank target stays a real-device target.
- **Opening became slower at first, and was brought back.**
  The first benchmark run of the canvas opened the text document 39% and the scan 50% slower than the single-page viewer (phone emulator, time to full display), beyond the gate's tolerance.
  Three causes: pages planned ahead competed with the visible pages for the engine from the first moment, the canvas learned its size one frame late, and all page sizes were read before showing anything.
  With each fixed, the warm opens take 153 ms (text) and 199 ms (scan), against 132 and 166 ms before; the remaining difference is real work, since the view now counts as complete only when every visible page is drawn, which on a phone screen includes the top of page 2.
  Hardware bitmaps cost nothing measurable on this path (measured with and without).
- **A real bug found by the new corpus check**: four corpus files have page trees that promise more pages than they hold (for example `pdfium/named_dests_old_style.pdf` counts two pages and holds one).
  MuPDF reports the missing page as an argument error, which the engine passed on as if the caller had erred; scrolling to such a page would have crashed the viewer.
  A page MuPDF cannot load for any reason now counts as damaged, as `pageSizes` already treated it; `MissingPageTest` reproduces it, and the corpus test now names any file for which the engine rejects a valid call instead of stopping.
  The viewer shows such a page as damaged, with its message at the top of the page so it is seen as soon as the page scrolls in.
- **A latent bug in turning pixels into bitmaps**: the bitmap's native code crashes the app on a read-only heap buffer, which the engine API allows; the engines happened to hand out direct memory.
  Pixels in any other memory are now copied to direct memory first; found by the first device test on the fake engine.

## Consequences

- Opening shows the pages on screen as soon as their base images are rendered; zooming is instant and then sharpens.
- Memory for rendered pages is bounded by the budget at any document length, and lives in graphics memory.
- Editing (Phase 2) must invalidate a page's images in the cache along with its display list in the engine.
- Follow-ups: smart double-tap zoom to a column, fit-page and two-page layouts (Phase 1 paging task), keyboard scrolling, a scroll position indicator, and an overscroll effect at the ends.
