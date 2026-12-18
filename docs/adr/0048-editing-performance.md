# ADR 0048: Editing performance

Status: accepted, 2026-12-18 (Phase 2 task 14).

## Context

Editing has to feel as immediate as reading (`PLAN.md` section 7): a stroke, an undo or a redo shows on the page within one frame, a large file saves without running out of memory, and a page full of annotations scrolls like any other.
None of this was measured until now: the benchmarks covered opening, reading, searching, drawing ink and saving one annotation incrementally (ADR 0007, ADR 0036).

Measured first, the redraw after an undo took 14 ms on average on the phone emulator and 17 ms on the Android 9 emulator, with steps up to 22 ms.
Its trace showed where: the engine rendered the whole page again (5 ms), the pixels became a GPU bitmap (about 4 ms), then the result waited for the main thread.
The first two grow with the pixels rendered, yet an edit changes a small part of a page.

## Decision

- **Only what changed is rendered again** (`PageImageCache`, `PageRenderer`).
  An edit's `PageChange` areas mark the images they touch stale, as before (ADR 0035), and each image now also keeps the box of pixels that changed, rounded out and widened by `PageChange.SMOOTHED_EDGE_PIXELS` (2), as far as smoothing an edge reaches.
  The renderer asks the cache what to render next for an image (`nextRender`): the box alone, drawn over the image as a patch, unless the image is a thumbnail, more than half of it changed, or it has 32 patches already; then the whole image, as before.
  The canvas draws an image's patches with the image's own transform, so each falls on the pixels it replaces at any zoom.
- **Patches do not pile up**: an image with 4 patches is rendered whole again once nothing else is missing, which replaces them.
  Rendering whole at the fourth patch instead made every fourth edit as slow as before.
- **The screen shows the page as it is**: `EditRedrawTest` compares the canvas after an edit, with its patches, with the canvas once the page is rendered whole again.
- **The engine reports every changed pixel**: `DocumentEditingContract` checks, on the fake, MuPDF in process and the isolated engine, that every pixel an edit, a move, a restyle, a deletion, an undo and a redo changes lies within 2 pixels of the areas reported, at a zoom where edges fall inside pixels (`ChangedPixels`).
- **A region rendered alone is the page's, but for smoothing at its border**: MuPDF cuts what it draws at the region's border and rounds the cut ends to its sample grid, which moves a smoothed edge crossing the border by up to one of its 15 rows of samples (17 levels of 255).
  So a few pixels along such edges differ slightly, exactly as where tiles meet (ADR 0009); the contract allows that much, on at most one channel in 50.
- **The redraw is measured** from the engine's result until every visible page has its new image, the trace section `Papricot.editRedrawn` (`EditRedraw.kt`).
  The renderer lets waiting code go as soon as the last image arrives (`awaitViewReady`), where watching `isViewComplete` learns of it only at the next frame.
- **Benchmarks**:
  - `EditBenchmark` (`:benchmark:engine`, in process and across processes, on the 1,000-page document): the first edit after opening, which reads the document's objects once (ADR 0047); an edit; undo; redo; an undo and the render of what it changed at phone width; and saving in full.
  - `UndoBenchmark` (`:benchmark:startup`): a stroke, then undo and redo four times each from the bar, measuring frames and `Papricot.editRedrawn` (average and slowest per iteration).
  - `AnnotatedScrollBenchmark`: flinging past the tenth page of `annotated-100.pdf`, which has 10,000 annotations of four kinds, each with its own appearance stream, as editors write them (`tools/benchmark/make_documents.py`).
- **Targets** (`benchmark/baselines.json`): one frame (16 ms) for the engine's edit, undo, redo and patch, and for the redraw's average and slowest step; 25 ms for saving the 1,000-page document in full, as for saving it incrementally.
  The slowest step is checked against its target only, like frame overrun: a single worst case is too uneven for a baseline.
  Frames late while undoing or scrolling past the annotations are real-device targets, as for reading (ADR 0009).
- **Saving large files** (`LargeDocumentSaveStressTest` in `:app`): the 1,000-page document and a 1 GB scan, each opened from Downloads through the system picker, given a square and saved from the menu, incrementally and in full (a line before the header, `StressDocuments.GATEWAY_LINE`, makes MuPDF unable to append, ADR 0036).
  The engine that opened the document saves it, the app's Java heap grows by less than 16 MB, the file has the change, and nothing is left in private storage.
- **The Baseline Profile includes annotating**: the journey draws two strokes, takes one back, makes it again and takes both back.

## Consequences

- Undo, redo and every edit that changes a small part of a page show in a few milliseconds, whatever the page's size on screen.
- An image may be drawn as itself plus up to 32 patches for a moment; the extra memory counts against the cache's budget like any image, and goes with the image.
- A patch differs from a whole render by at most one sample row of smoothing along edges crossing its border, as tiles already do; the image rendered whole later replaces it.
- A change to how MuPDF reports changed areas, or draws regions, fails `DocumentEditingContract` on the device.

## Verification

- Before patches, on the phone and Android 9 emulators: the redraw after an undo took 13.7 and 17.0 ms on average, with steps up to 22 ms; after, 6.0 and 7.1 ms, the slowest step of an iteration 10.6 and 9.5 ms (medians).
  Rendering whole at the fourth patch, tried first, made every fourth step 23 ms.
- `EditBenchmark` medians on the phone and Android 9 emulators, in the isolated engine: the first edit 10.8 and 13.7 ms (the reading of the document's objects for ADR 0047 included), an edit 3.7 and 4.8 ms, undo 0.2 and 0.8 ms, redo 0.9 and 1.1 ms, an undo with the render of what it changed 1.5 and 3.0 ms, saving in full 15.8 and 21.7 ms.
  A whole page at phone width took 4 to 6 ms to render.
- `AnnotatedScrollBenchmark`: frames take 2.1 and 5.2 ms of work at the median, 6.8 and 13.7 ms at P99, and none is late on the phone emulator.
  With 20 pages, the phone emulator froze for about a second at each fling back from the end, also with 100 annotations instead of 10,000 and without any: its host graphics stack (allocator, composer and `eglSwapBuffers` all waiting), not the app; the plain `ScrollBenchmark` never reaches a document's end, and real phones judge frames (ADR 0009).
- `LargeDocumentSaveStressTest` on both emulators: the four saves pass, the heap growing by at most 1.8 MB and the engine using about 95 to 116 MB; a 1 GB save takes 11 to 29 s, written and checked by the engine.
  Its first run on Android 9 found that a test reading part of a file through the shell and closing it early takes the instrumentation down there; the test helper (`DownloadsTestFile`) now asks the shell for that part only.
- `DocumentEditingContract` passes on the fake, MuPDF in process and the isolated engine on both emulators; on MuPDF, a region rendered alone differed from the page by up to 11 levels along clipped edges, and by at most one level elsewhere.
- `EditRedrawTest`: after an edit, the screen with patches is the screen after a whole render to within 2 levels, at zoom 1 and zoomed into tiles, on both emulators; patches drawn a pixel to the right fail it (200 and 502 pixels).
