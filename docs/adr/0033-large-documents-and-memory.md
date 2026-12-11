# ADR 0033: Large documents and memory

Status: accepted, 2026-12-10 (Phase 1 item 26).

## Context

`PLAN.md` section 7 asks that 5,000-page and 1 GB files open and scroll without running out of memory, and that page images stay within about 40% of the memory class and are trimmed when Android asks.
The document canvas already kept its images within that budget (ADR 0009), checked by JVM tests and by `DocumentCanvasTest` on the fake engine; nothing had tried the real app and engine with files that large.

The first stress runs found three things:

- **The engine process held more than the app.**
  MuPDF keeps what it decodes (images above all, fonts) in a store for reuse, 256 MB at most by default.
  After a 1 GB scan, the engine's PSS was 320 MB on the phone emulator and 365 MB on the Android 9 emulator, which has 2 GB of memory; the app's own was 140 MB and 90 MB.
- **The engine kept it after the document closed**, as long as the process lived: the store and the render bitmaps (`RenderBitmaps`, up to 48 MB) are the process's, not a document's.
  Android's memory trim levels do not help there: Android sends them to a bound service's process only once that process itself is in the background, which an engine bound by a shown app never is.
- **The app took back at once what it gave back.**
  On a trim with the document on screen, the renderer kept only the visible pages, then rendered the pages ahead again in the next frame.

## Decision

- **MuPDF's store is sized to the device**: 25% of the memory class Android gives the app (48 MB on the Android 9 emulator, 64 MB on the phone emulator), given to MuPDF before its context is made (`FZ_JAVA_STORE_SIZE`, read in `platform/java/jni/context.c`; `MuPdfDocumentEngine.loadNativeLibrary(storeBytes)`).
  This is the same measure as the app's page images, so a device with less memory gets a smaller cache in both processes.
- **The engine gives its caches back when it has had no document for 5 seconds**: the store is emptied and the render bitmaps kept for reuse are freed (`MuPdfSession.IDLE_MS`, `MuPdfDocumentEngine.trimStore`); a document opening before then cancels it.
  Freeing them at the very close made the next document pay for making them again: the first page's text in the engine process took 40% longer on the Android 9 emulator (`EngineBenchmark.firstPageText[remote]`).
  MuPDF lets the store be emptied at any time; what a running render uses stays its own (`StoreTrimTest`).
- **The engine also trims its store on Android's request** (`EngineService.onTrimMemory`): emptied from `TRIM_MEMORY_BACKGROUND` up, halved from `TRIM_MEMORY_RUNNING_LOW` up, for the cases where Android does send them.
- **Memory given back stays given back while the view does not change** (`PageRenderer.trimMemory`): after a trim, only what is on screen is rendered until the reader moves on to other pages, then the pages ahead are rendered again as before.
- **Stress tests in the real app** (`LargeDocumentsStressTest`, `:app`, Android 9 and 17), with documents written on the device for each run (`StressDocuments`, `:core:testing`): a 5,000-page text document and a 1 GB scan (four distinct full-page JPEGs at 200 dpi, each page its own copy, in a page tree of 100 pages a branch).
  Each opens from a view intent, is flung through and taken by "Go to page" to its middle, its end, its start and three quarters in.
  At every step the document must still be shown, by the engine process that opened it, with its page images within their budget; at the end the app's Java heap must have grown by less than 16 MB (measured: 0.4 to 2 MB) and the engine's live native memory, with no document open, must be under 24 MB (measured: 7 to 11 MB).
  A third test checks trimming under pressure: `am send-trim-memory` with `RUNNING_CRITICAL` leaves only the images on screen, and they stay that way; once the activity is stopped, the background level leaves nothing, and nothing is rendered until the app is brought back from Recents, where the page is drawn again.
  Android refuses `am send-trim-memory` with background levels for a process that runs tests, so the test hands that level to the application and activity as Android would.

## Consequences

- After the 1 GB scan, the engine's PSS is 109 MB on the phone emulator (was 320 MB) and 190 to 215 MB on the Android 9 emulator (was 365 MB); with no document open, 46 MB on the phone emulator.
- On Android 9, the allocator (jemalloc) keeps freed memory resident for a while after the document closes: live allocations fall to about 10 MB at once, the PSS only some time later, without the app doing anything (seen falling to 65 MB by the next test).
  Forcing it back would need native code of the app's own (`mallopt(M_PURGE)`), which the app does not have; not worth a native library for an Android version whose allocator lets go on its own.
- On the Android 9 emulator the engine's live native memory while reading the scan is still about 180 MB, more than its store and bitmaps explain; how MuPDF's memory is spent there (decoded images in flight, display lists of four pages rendering at once) is not measured yet.
- A scan read backwards decodes its images again sooner than with MuPDF's 256 MB store; opening the scan and going to a page stay within their baselines (the scan opens 1% to 8% slower, within the tolerance).
- The tests take about a minute and a half per device, most of it writing the 1 GB file and reading it.
