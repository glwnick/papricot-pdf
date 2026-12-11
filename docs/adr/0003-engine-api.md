# ADR 0003: Engine API shape, fake engine and shared contract tests

Status: accepted, 2026-11-26.

## Context

Features must never touch MuPDF (`PLAN.md` section 5.2).
The real engine runs in an isolated process (`PLAN.md` section 4.3), so every call may cross a process boundary, and that process may die at any time.
JVM tests of ViewModels, tile math and save logic need an engine that is fast, deterministic and able to simulate failures.

## Decision

`:core:model` holds plain domain types: `PageIndex`, `Point`, `Rect`, `Quad`, `PageSize`, `DocumentInfo`, `DocumentMetadata`, `PdfVersion`, `DocumentSecurity`, `Link`, `LinkTarget`, `OutlineItem`.
Coordinates are PDF points on the page as displayed, with the origin at the top-left and y growing downwards.

`:core:engine-api` is a pure Kotlin module with these rules:

- `DocumentEngine.open(source, password)` is stateless.
  It returns `Opened`, `PasswordRequired`, `IncorrectPassword` or `Failed(Unreadable | ReadError | EngineDied)`.
  Retrying a password means calling `open` again, so nothing depends on engine state surviving between attempts.
- `DocumentSource` is random-access bytes (`size` plus positional `read`).
  It covers SAF file descriptors, memory and anything else, and maps directly onto MuPDF's seekable streams.
  The caller owns the source and keeps it open while sessions use it.
  `FileDescriptorSource` is the descriptor-backed implementation (pure Java, positional `FileChannel` reads); an engine in another process receives a duplicate of the descriptor instead of the bytes.
- `DocumentSession` holds one open document.
  Every function suspends, is cancellable, and may be called concurrently; the implementation serializes as the engine needs.
  Expected outcomes are values.
  Programming errors throw `IllegalArgumentException` or `IllegalStateException`.
  Environment failures throw the sealed `EngineException`: `DocumentDamagedException` or `EngineDiedException`.
- `DocumentPassword` hides its value from `toString`, so it cannot leak into logs by accident.
- Rendering takes a `RenderRequest`: page, zoom in pixels per point, and a `PixelRegion`, which is a tile of the page rendered at that zoom.
  Page pixel sizes round up like MuPDF's `fz_irect_from_rect`.
  The engine returns `RenderedPixels`, memory it owns (heap in the fake, `SharedMemory` across processes), in RGBA_8888 premultiplied layout.
  That is exactly Android's `ARGB_8888` memory layout, so a tile reaches a `Bitmap` in one copy.
  A caller-supplied buffer was rejected because it would cost an extra copy across processes.
- Zoom is capped at 64 (6400%) and one request at 4096 x 4096 pixels, which bounds the memory a single call can claim.

The API covers reading only: page sizes, rendering, text, search, links and outline.
Page sizes also come in batches (`pageSizes`, up to 1,024 pages per call, null for a page too damaged to load), so a viewer lays out a whole document in a few calls (added 2026-11-27, ADR 0009).
`DocumentInfo.repaired` says whether the engine had to repair a damaged file to open it (added 2026-12-03, ADR 0019).
`DocumentInfo.version` and `DocumentInfo.security` give the PDF version, the encryption and the uses a document denies its reader (added 2026-12-07, ADR 0027).
Annotation, form, signing, page organization and save interfaces are added in the phase that implements them.
Each new interface comes with contract tests and a fake implementation.

`:core:testing` provides:

- `FakeDocumentEngine` with `FakeDocument` and `FakePage` written in code.
  Pages hold boxes that are really painted, text runs for text and search, links, an outline and a password.
  Its test hooks are a log of render requests, a suspend hook before each render (to test cancellation and ordering), simulated engine death, damaged pages and leak detection for sessions and pixels.
- `DocumentEngineContract`, an abstract JUnit suite that every engine must pass, checked against the content of `smoke.pdf` (`SmokeDocument` describes it).
  The fake runs it on the JVM now.
  The MuPDF engine runs the same suite in instrumented tests, both in process and across processes (ADR 0004), so the fake cannot drift from the real behavior.

## Consequences

- Features and ViewModels are tested on the JVM in milliseconds, including engine crashes and cancelled renders.
- The isolated-process client and the in-process MuPDF engine implement the same interface and are checked by the same tests.
- Pixel rendering in the fake is a simple per-pixel fill; it is not meant for large images or performance measurements.
- The fake opens only its own sources, and real engines find no document in them, so a test cannot mix the two by accident.
