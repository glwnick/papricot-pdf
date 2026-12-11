# ADR 0008: Engine fast path: display lists, parallel replay, reused memory

Status: accepted, 2026-11-27.

## Context

ADR 0004 left three follow-ups for rendering speed: pixels were copied twice inside the engine, every call loaded its page again, and shared memory was allocated per render.
The tiled canvas (Phase 1) will ask for many tiles of the same pages at once, so a page must not be interpreted again for every tile, and tiles must not wait for each other.
The benchmarks (ADR 0007) measured the starting point: four 512-pixel tiles of a dense drawing took as long in parallel as one after another (416 and 420 ms on the phone emulator), because the per-document lock serialized everything.

## Decision

- **Display lists.**
  `MuPdfSession` interprets a page once into a MuPDF display list (its recorded drawing) under the document lock, and keeps the lists of the 8 most recently rendered pages (`DisplayListCache`).
  Every tile and zoom replays the list, with the tile as scissor rectangle, so MuPDF skips everything outside the tile.
- **Parallel replay.**
  Replaying happens outside the document lock on `Dispatchers.Default`, so tiles of the same or different pages render on all cores at once.
  MuPDF supports this: the Java bindings clone the context per thread, and display lists may be replayed from several threads while the document is used by one (ADR 0002).
  A list in use is never destroyed under a render: uses are counted, an evicted list is destroyed when its last use ends, and a closed session destroys its document only when no render uses one of its lists.
  The document's source closes after that too (`MuPdfSession.closeAndRelease`, fixed 2026-12-02): the engine process used to close it together with the session, so a render still reading the file reported its page as damaged (5 of 60 runs of the contract's `closingWhileRenderingIsSafe` on the phone emulator; `CloseAndReleaseTest` reproduces it every time).
- **Pages stay loaded.**
  The 8 most recently used pages stay loaded (only touched under the document lock), so page size, text, search and links do not load them again.
- **Drawing without the Java heap.**
  MuPDF draws through the bindings' `AndroidDrawDevice` straight into a reused `Bitmap` (`RenderBitmaps`, up to 48 MB per engine process), which is copied once into the shared memory the app supplied.
  Before, the pixels went from a MuPDF pixmap into a new Java array (6.6 MB for a phone-width page) and from there into shared memory.
- **Shared memory is reused.**
  The app keeps released shared memory regions for reuse at their exact size (`SharedMemoryPool`, up to 32 MB), instead of creating one per render.
  A region whose render failed or was cancelled is never reused, because the engine may still write to it.
- **Cancellation stays exact.**
  An aborted display list build is never cached, a result produced while its call was being cancelled is released (`runAbortable`'s `discard`), and a cancellation wins over any error the abort caused.

## Alternatives considered

- **Sending `Bitmap` objects over binder** (or `Bitmap.asShared()` on Android 12 and newer) could save the copy into shared memory.
  Rejected: unpacking a parcelled bitmap means native code in the app parsing data from the engine process, which is the untrusted side; raw pixels of a size the app chose need no parsing.
- **Our own JNI code** to make MuPDF draw straight into the shared memory would save one more copy.
  Rejected for now: it would add native code of our own next to the vendored library for about a millisecond per phone-width page.
- **`HardwareBuffer`** would avoid the app-side upload, but filling one from the CPU needs the NDK.

## Verification

- New `DocumentEngineContract` cases, run against the fake, MuPDF in-process and the isolated engine on Android 9 and 17: tiles rendered in parallel match the same tiles rendered one by one byte for byte; a cancelled render leaves the session usable; closing a session while renders run is safe.
- All 3,866 corpus files pass through the new path on both emulators.
- Benchmarks, phone emulator (Android 17), median, before and after:

  | Benchmark | Before | After |
  |---|---|---|
  | Four 512-pixel tiles of a dense drawing at 400%, in parallel | 416 ms | 31 ms |
  | The same four tiles one by one | 420 ms | 99 ms |
  | One such tile again | 107 ms | 27 ms |
  | Page 1 of the text document at phone width, right after opening | 19.4 ms | 12.8 ms |
  | Page 1 of the scan, right after opening | 59.4 ms | 52.6 ms |
  | Page 1 of the dense drawing, right after opening | 307 ms | 301 ms |

  The process boundary now costs about 1 ms for a phone-width text page (in-process 11.5 ms, isolated 12.8 ms), down from about 4 ms.
  The first render of a dense page is dominated by MuPDF's rasterizer; the tiled canvas (Phase 1) shows a low-resolution version first.

## Consequences

- The tiled canvas can ask for all visible tiles at once and get them in parallel.
- Each open document holds up to 8 loaded pages and 8 display lists in the engine process; a dense page's list can take a few megabytes.
  Editing (Phase 2) must drop a page's list and loaded page when the page changes.
- A compromised engine that kept a reused shared memory region could change pixels the app later reads from it; pixels are all such a region ever holds.
