# Private PDF Reader and Editor for Android - Project Plan

Status: Phase 1 (the reader) built and tested, 2026-12-10; decisions in [section 19](#19-open-decisions).
How it is built, tested and checked on real devices: [section 13](#13-how-the-project-is-built).
Name: "Papricot" (store title "Papricot: PDF Reader & Editor"), package `eu.gn33.papricot`, published on Google Play; it was "OpenLeaf PDF" until 2026-12-08 (see [decisions](#19-open-decisions)).

---

## 1. Vision and non-negotiable principles

A native Android app that reads, annotates, fills, signs, organizes and edits PDF files.
It is fast, works fully offline, and treats the user's documents as nobody else's business.

These principles are product requirements, not marketing.
Every design decision below is checked against them.

1. **Zero data collection.**
   No analytics, no telemetry, no crash reporting service, no advertising ID, no account, no "anonymous usage statistics".
   Nothing leaves the device unless the user explicitly shares a file through Android's share sheet.
2. **No network access at all.**
   The app does not declare the `INTERNET` permission.
   This is the strongest privacy guarantee Android offers, because the OS itself blocks every socket, including from third-party libraries.
3. **No ads, no paywalls, no limitations.**
   No feature gates, no "Pro" tier, no watermarks, no page or file size caps, no trial periods, no nag screens, no rating prompts.
   The only limits are physical ones (device memory and storage), and the app must degrade gracefully at those limits instead of refusing.
4. **Free and open source.**
   Full source is public, builds are reproducible, and anyone can verify that the shipped APK matches the source.
5. **Native quality.**
   Kotlin, Jetpack Compose, a native C rendering engine, 60/120 fps scrolling, Material 3, tablets, foldables, Chromebooks, stylus and keyboard support.
6. **Standards correctness.**
   Files saved by the app must open correctly in Adobe Acrobat, Chrome (PDFium), Firefox (pdf.js), Apple Preview and the app itself.
   This is verified automatically against PDFium, pdf.js, Poppler and Ghostscript by the local gates, and spot-checked in Acrobat and Preview at phase checkpoints.
   The app never silently corrupts or downgrades a document.

---

## 2. Feature scope

Priority legend: **P0** = required for 1.0, **P1** = shortly after 1.0, **P2** = later.

### 2.1 Reading

| Feature | Priority | Notes |
|---|---|---|
| Open PDF from file picker, other apps (VIEW/SEND/EDIT intents), recents | P0 | Storage Access Framework (SAF), no broad storage permission |
| Encrypted PDFs (RC4, AES-128, AES-256), password prompt | P0 | Passwords never persisted |
| Damaged/broken PDF repair on open | P0 | Engine repair mode, warn user |
| Continuous vertical scroll, single page, horizontal paging | P0 | |
| Dual page / book mode (cover page option), RTL page order | P0 | Tablets and landscape |
| Pinch zoom, double-tap smart zoom (to column/paragraph), fit width/page | P0 | |
| Tiled high-resolution rendering at any zoom | P0 | See [rendering pipeline](#53-rendering-pipeline) |
| Page thumbnails strip/grid | P0 | |
| Outline / table of contents navigation | P0 | |
| Internal links, external links (confirmation dialog, opens browser) | P0 | App itself never fetches the URL |
| Go to page, page slider with preview | P0 | |
| Full-text search with result list, highlights, match case/whole word | P0 | Background search, cancellable |
| Text selection, copy, share, "Process text" to other apps | P0 | Delegates translate/dictionary to apps the user chose |
| Night mode with smart inversion (keeps images natural), sepia, custom colors | P0 | |
| Remember last position per document | P0 | Stored locally, can be disabled |
| User bookmarks (app-side and optionally written to PDF outline) | P0 | |
| Reflow mode (text re-laid for small screens) | P1 | Engine structured-text extraction |
| Read aloud (Android TextToSpeech) with sentence highlighting | P1 | Uses the user's installed TTS engine |
| Presentation mode (full screen, tap/remote to advance) | P1 | |
| Auto-crop margins | P1 | |
| Multi-document tabs, multi-window, split screen, open in new window | P1 | `documentLaunchMode`, foldable dual pane |
| Side-by-side compare of two documents, text diff | P2 | |
| Other formats via engine: XPS, OpenXPS, EPUB, FB2, CBZ, SVG, TIFF, images | P1 | Read-only, "Convert to PDF" offered |
| Print via Android print framework | P0 | Option to flatten annotations |
| Attachments (embedded files) list, open, extract | P1 | |
| Document properties and metadata viewer | P0 | |
| Layers (Optional Content Groups) toggle | P1 | |
| Volume-key page turn, keep screen on, orientation lock | P0 | |
| Keyboard shortcuts, mouse wheel zoom, right-click menus | P1 | ChromeOS and desktop mode |

### 2.2 Annotating

| Feature | Priority | Notes |
|---|---|---|
| Highlight, underline, strikeout, squiggly on selected text | P0 | Standard PDF markup annotations |
| Free-hand ink with stylus pressure, palm rejection, low latency | P0 | `androidx.ink` front-buffered rendering |
| Shapes: rectangle, ellipse, line, arrow, polygon, polyline, cloud | P0 | |
| Text box (FreeText), callout | P0 | |
| Sticky notes (Text annotation) with replies and status | P0 | |
| Stamps: built-in (Approved, Draft...), custom image stamps, date stamps | P1 | |
| Eraser (stroke and partial), lasso select, move, resize, recolor | P0 | |
| Annotation list panel, filter by type/author, jump to | P0 | |
| Undo/redo with unlimited history per session | P0 | Engine journal |
| Author name (blank by default, set locally in settings) | P0 | Never taken from accounts |
| Flatten annotations into page content | P1 | |
| Import/export annotations (XFDF/FDF) | P2 | |
| Measurement tools (distance, area with scale) | P2 | |

### 2.3 Forms

| Feature | Priority | Notes |
|---|---|---|
| Fill AcroForm fields: text, checkbox, radio, combo, list, date | P0 | Correct appearance streams |
| Form JavaScript for calculations, formatting, validation | P0 | Sandboxed, can be disabled in settings |
| Tab/next field navigation, keyboard-friendly | P0 | |
| Reset form, flatten form | P1 | |
| Export/import form data (FDF/XFDF/JSON) | P2 | |
| Create and edit form fields | P2 | |
| XFA forms | Out of scope | Deprecated in PDF 2.0, no open-source engine supports dynamic XFA, show clear explanation and render the static fallback if present |

### 2.4 Signing

| Feature | Priority | Notes |
|---|---|---|
| Handwritten signature/initials: draw, type, import image, saved locally | P0 | Saved signatures in app-private encrypted storage |
| Place signature as annotation or flattened content | P0 | |
| Digital signatures (PAdES baseline B-B) with PKCS#12 file or Android KeyChain certificate | P1 | BouncyCastle CMS via engine signer callback |
| Validate existing signatures, show signer, integrity and modification state | P1 | Offline validation against system trust store plus user-imported trust anchors |
| Self-signed certificate generator for personal use | P1 | |
| Timestamps (B-T) and long-term validation (B-LT/B-LTA) | Out of scope | Require contacting a TSA/OCSP server, conflicts with "no network", revisit only as an explicit user decision |

### 2.5 Page organization and document tools

| Feature | Priority | Notes |
|---|---|---|
| Page organizer grid: reorder (drag), rotate, delete, duplicate | P0 | |
| Insert blank page, insert pages from another PDF, insert images as pages | P0 | |
| Extract pages to new PDF, split by ranges/every N pages/bookmarks | P0 | |
| Merge multiple PDFs and images into one | P0 | Preserve outlines and links where possible |
| Crop pages, resize pages (e.g. Letter to A4) | P1 | |
| Compress/optimize: image downsampling, recompression, garbage collection, object streams, font subsetting | P0 | Show before/after size estimate |
| Password protect (AES-256), set permissions, remove password (with known password) | P0 | |
| Edit metadata (title, author, subject, keywords) | P0 | |
| Remove hidden data: metadata, XMP, JavaScript, attachments, thumbnails, hidden layers | P0 | Privacy "sanitize" tool |
| Edit outline/bookmarks in the PDF | P1 | |
| Page numbers, headers/footers, Bates numbering | P1 | |
| Watermark (text/image), added by the user only | P1 | The app never adds its own watermark |
| Batch operations across multiple files | P2 | |

### 2.6 Content editing

| Feature | Priority | Notes |
|---|---|---|
| Add text with bundled or user-imported fonts | P0 | Fonts embedded and subset on save |
| Add images, move/resize/rotate/delete images | P1 | |
| True redaction (removes underlying text, image pixels and vector content), search-and-redact | P0 | Must remove content, not just draw black boxes, verified by tests |
| Edit existing text (paragraph-level) | P2 | Hardest feature in the domain, see [risks](#17-risks-and-mitigations) |
| Replace/extract images | P1 | |

### 2.7 Scan, OCR and conversion

| Feature | Priority | Notes |
|---|---|---|
| Camera document scanner: edge detection, perspective correction, filters, multi-page | P1 | CameraX plus OpenCV, no Google ML Kit |
| OCR to searchable PDF (invisible text layer), per-page or whole document | P1 | Tesseract via the engine, on-device |
| OCR language packs: bundled core set, import additional `.traineddata` files | P1 | No in-app download, see [privacy](#4-privacy-and-security-design) |
| Images (JPEG/PNG/WebP/HEIC) to PDF | P0 | |
| TIFF images to PDF | P1 | Left out of 1.0 (2027-01-01): Android cannot read them, the engine could |
| PDF to images (PNG/JPEG, chosen DPI) | P0 | |
| PDF to plain text / Markdown / HTML | P1 | |
| PDF to DOCX, Office to PDF | Out of scope for now | No mature on-device open-source path, Office to PDF would need LibreOffice (hundreds of MB), revisit later |

### 2.8 Library and files

| Feature | Priority | Notes |
|---|---|---|
| Recents with thumbnails, favorites, search recents | P0 | Can be disabled, cleared, or use incognito mode |
| Browse folders the user granted via SAF tree access | P1 | No `MANAGE_EXTERNAL_STORAGE` |
| Pinned home-screen shortcuts to documents | P1 | |
| Works with any document provider (local, SD card, USB, cloud apps the user installed) | P0 | The app never talks to cloud services itself |

### 2.9 Accessibility and internationalization

- TalkBack support for all UI and for page content (virtual accessibility tree built from extracted text, reading order from tagged PDF structure when present).
- Respect system font size and display size, minimum 48dp touch targets, WCAG AA contrast, full keyboard and switch-access navigation.
- Reflow mode doubles as a low-vision mode.
- Full RTL layout support, bidirectional text selection, CJK and vertical text handling.
- Translations through a libre-friendly platform (Hosted Weblate offers free plans for libre projects).

---

## 3. Key technology decision: the PDF engine

This choice determines quality, feature ceiling and license more than anything else.

### 3.1 Options

| Engine | License | Rendering | Editing/annotations | Forms | Redaction | OCR | Notes |
|---|---|---|---|---|---|---|---|
| **MuPDF** (Artifex) | AGPL-3.0 or paid commercial | Excellent, fast | Full annotation API with appearance generation, journal-based undo/redo | AcroForm plus JavaScript (MuJS) | True content redaction | Built-in Tesseract integration | Official Java/JNI bindings for Android, active releases (1.28.x in 2026) |
| **PDFium** (Google) | BSD-3 / Apache-2.0 | Excellent (Chrome's engine) | Basic editing API, weaker appearance generation | Good (Chrome's form filler) | No built-in redaction | None | No official Android bindings, needs own JNI layer, editing features need significant extra work |
| **PDFBox-Android** | Apache-2.0 | Slow, not suitable for viewing | Good structural editing | Good | Manual | None | Pure Java, useful as a secondary manipulation tool only |
| **androidx.pdf** (Jetpack) | Apache-2.0 | Uses the platform PDF renderer | Ink annotations via `EditablePdfViewerFragment`, reached beta in Aug 2026, editing APIs still partly experimental | Basic | No | Hook only | Depends on Android SDK extensions, features vary by device, too limited for "no limitations" |
| **pdf.js in WebView** | Apache-2.0 | Good | Limited editor | Good | No | No | Not native, weaker performance on large files |

### 3.2 Recommendation: MuPDF, app licensed AGPL-3.0-or-later

Reasons:

- It is the only open-source engine that covers rendering, annotations, forms, redaction, OCR, page manipulation, encryption and optimization in one coherent, well-tested library.
- Fewer engines means fewer native attack surfaces, one memory model and one set of bugs.
- Undo/redo and crash recovery come almost free through MuPDF's document journal.
- AGPL fits the product: the app is free and open source anyway, and the AGPL network clause is irrelevant for an offline app (it behaves like GPL-3.0 here).
- Apache-2.0, MIT, BSD and OFL dependencies are all compatible with AGPL-3.0.

Consequences to accept:

- The whole app must be published under AGPL-3.0-or-later (or a compatible license), with full source for every release.
- No closed-source forks are possible without buying a commercial MuPDF license.

Fallback (if a permissive license is required): PDFium for rendering and forms, PDFBox-Android or qpdf for structure, own implementations for redaction and appearance generation, Tesseract added separately.
Expect substantially more engineering and a lower ceiling for editing quality.
The engine abstraction in [5.2](#52-module-structure) keeps this switch possible.

---

## 4. Privacy and security design

### 4.1 Privacy guarantees and how they are enforced

| Guarantee | Mechanism | Automated check |
|---|---|---|
| No network | No `INTERNET` / `ACCESS_NETWORK_STATE` permission | The build fails if the merged manifest contains any permission not on an allowlist |
| No trackers in dependencies | Dependency allowlist, no Google Play Services, Firebase, ML Kit, Play Core, crash SDKs | The gates run an Exodus Privacy style tracker-signature scan and F-Droid's scanner on the APK, Gradle dependency verification with checksums |
| No crash reporting service | Native and JVM crashes written to a local log in app-private storage | Settings screen "View crash log" with a user-initiated "Share" button |
| No cloud backup of user data | `dataExtractionRules` exclude everything from cloud backup, device-to-device transfer of settings only | Unit test parses the rules XML |
| No hidden history | Recents, positions and thumbnails are optional, clearable, and disabled in incognito mode | UI tests |
| Screen privacy | Optional `FLAG_SECURE` to hide content from recents and screenshots | UI test |
| Keyboard privacy | Password fields and incognito text inputs set `IME_FLAG_NO_PERSONALIZED_LEARNING` | Lint rule / UI test |
| Passwords never stored | Document passwords live only in memory for the session | Code review rule, test |
| Saved signatures protected | Stored in app-private storage encrypted with an Android Keystore key, optional biometric unlock | Instrumented test |
| No identity leakage into files | Annotation author is blank by default, "Producer" field configurable, sanitize tool removes metadata | Round-trip tests inspect saved files |
| Verifiable builds | Reproducible builds, F-Droid builds from source, published SHA-256 of release APKs | The gates compare two independent builds |

Note on things outside the app's control, to be stated honestly in the About screen and privacy policy:

- When the user opens an external link, the browser handles it.
- Read aloud uses whichever TTS engine the user installed.
- Opening files from a cloud provider app means that provider app handles the transfer.

### 4.2 Permissions

Declared:

- `CAMERA` (scanner only, requested at first use).
- `POST_NOTIFICATIONS` (only if long background jobs like batch OCR show progress, requested at first use).
- Long jobs (batch OCR, big compressions) run through WorkManager first.
  Only if a foreground service is truly needed, declare `FOREGROUND_SERVICE` with the best-fitting type (`mediaProcessing` on API 35+, otherwise `specialUse` with a written justification for Play review); `dataSync` does not fit because nothing is transferred.
- `USE_BIOMETRIC` (optional signature vault lock, `docs/adr/0057-signature-vault.md`).

Explicitly not declared: `INTERNET`, `ACCESS_NETWORK_STATE`, `READ/WRITE_EXTERNAL_STORAGE`, `MANAGE_EXTERNAL_STORAGE`, `READ_MEDIA_*`, location, contacts, accounts, `QUERY_ALL_PACKAGES`.

### 4.3 Security against malicious PDFs

PDFs are untrusted input parsed by native C code, so the engine is the main attack surface.

- **Run the engine in an isolated process.**
  A bound service declared with `android:isolatedProcess="true"` hosts MuPDF.
  An isolated process has no permissions, no file system access beyond what is passed in, and runs under a separate random UID.
  The main process passes `ParcelFileDescriptor`s for input and output files and receives rendered tiles through `SharedMemory` (or `HardwareBuffer`).
  A native crash in a malformed file kills only the engine process; the UI shows "this page could not be rendered" and restarts the engine.
- PDF JavaScript runs only inside that isolated process, is limited to the form API surface, and can be disabled entirely in settings.
- Native hardening: `-fstack-protector-strong`, `_FORTIFY_SOURCE=3`, full RELRO, PIE, no executable stack, 16 KB page alignment (required by Google Play for apps targeting Android 15+).
- HWASan/ASan and UBSan builds of the engine for the test suite.
- Fuzzing: MuPDF is fuzzed upstream by OSS-Fuzz; the project additionally fuzzes its own JNI/IPC layer and stream adapters with libFuzzer on host.
- Track MuPDF security releases and ship updates within days; Dependabot/Renovate for JVM dependencies.
- Links: show the full target URL before opening, never auto-open `file://`, `intent://` or `javascript:` URIs.
- Embedded files: never auto-open, warn before opening executables or unknown types.

---

## 5. Architecture

### 5.1 Tech stack

| Area | Choice |
|---|---|
| Language | Kotlin 2.x (JVM), C for engine glue |
| UI | Jetpack Compose, Material 3 (with Expressive components), adaptive layouts (`material3-adaptive`, `WindowSizeClass`) |
| Async | Kotlin Coroutines and Flow |
| Architecture | Unidirectional data flow (MVI-style ViewModels, immutable UI state) |
| DI | Hilt |
| Persistence | Room (recents, bookmarks, positions), Proto DataStore (settings) |
| Background work | WorkManager (OCR, batch, large compress jobs) |
| Ink | `androidx.ink` (low-latency stroke rendering, stroke geometry) |
| Camera | CameraX |
| Image processing | OpenCV (scanner edge detection, perspective, filters) |
| PDF engine | MuPDF built from source with the NDK, official `com.artifex.mupdf.fitz` Java bindings (Phase 0 confirms the binding coverage for journaling, redaction and the PKCS#7 signer callback against the actual source) |
| OCR | Tesseract + Leptonica compiled into the MuPDF build |
| Crypto/signatures | BouncyCastle (CMS/PAdES), Android Keystore and KeyChain |
| Fonts | Noto Sans/Serif/Mono (OFL) subset, plus CJK fallback, plus user-imported fonts |
| Min SDK | 28 (Android 9), covers the vast majority of active devices and gives `SharedMemory`, modern SAF |
| Target SDK | Latest stable (API 37 is installed on the dev machine), updated every year |
| ABIs | arm64-v8a, armeabi-v7a, x86_64 (x86_64 also serves the emulators) |
| Build | Gradle wrapper (Kotlin DSL), version catalog, convention plugins, JDK 21 toolchain, current NDK (r28 or newer, 16 KB pages by default), CMake |
| Architecture tests | Konsist (enforces module boundaries and naming rules) |

### 5.2 Module structure

```
:app                       Application, navigation, DI graph, manifest
:core:model                Pure Kotlin domain types (PageIndex, Rect, Annotation, FormField...)
:core:engine-api           Engine interfaces: DocumentEngine, Page, Renderer, Editor, Search, Ocr, Signer
:core:engine-mupdf         MuPDF implementation, runs inside the isolated process
:core:engine-ipc           AIDL contracts, SharedMemory tile transport, engine process lifecycle and restart
:core:rendering            Tile scheduler, bitmap pool, LRU caches, prefetching
:core:storage              SAF access, atomic save, recents/bookmarks (Room), file change detection
:core:signing              Certificates and their keys, PAdES signatures (BouncyCastle)
:core:settings             Proto DataStore
:core:ui                   Design system, theme, icons, shared components
:core:testing              Fakes (FakeDocumentEngine), test corpus access, screenshot test helpers
:feature:home              Recents, favorites, folders, open file
:feature:viewer            Document canvas, navigation, search, outline, thumbnails, TTS
:feature:annotate          Annotation tools, ink, annotation list
:feature:forms             Form filling UI
:feature:sign              Signature vault, placement, digital signing, validation
:feature:organize          Page organizer, merge, split, insert
:feature:tools             Compress, protect, metadata, sanitize, watermark, page numbers, convert
:feature:edit              Add text/images, redaction, (later) text editing
:feature:scan              Camera scanner
:feature:ocr               OCR jobs and language management
:feature:settings          Settings, about, licenses, crash log
```

Rules:

- Feature modules depend only on `:core:*`, never on each other.
- Only `:core:engine-mupdf` knows MuPDF exists; everything else uses `:core:engine-api`.
  This keeps the engine replaceable and allows a `FakeDocumentEngine` for fast JVM tests.

### 5.3 Rendering pipeline

```
 UI (Compose DocumentCanvas)
   |  viewport + zoom + visible pages
   v
 TileScheduler (main process)
   |  computes needed tiles per zoom level, cancels stale requests,
   |  prioritizes visible > near > prefetch
   v
 EngineClient --AIDL--> Engine process (isolated)
                           |  MuPDF display list per page (cached)
                           |  renders tile into SharedMemory buffer
   <-- tile handle --------
   v
 TileCache (LRU, sized from ActivityManager.memoryClass) -> Bitmap -> Canvas
```

Details:

- Each page is drawn as a low-resolution base bitmap plus high-resolution tiles (for example 512x512 px) for the current zoom, so zooming is instant (scaled base) and then sharpens.
- MuPDF display lists are built once per page and reused for all tiles and zoom levels.
- MuPDF contexts are cloned per worker thread with locking callbacks, giving parallel rendering of different pages.
- Requests are cancellable through MuPDF cookies so fast flings do not queue work.
- The document canvas is a custom Compose layout with its own scroll/zoom state and virtualization, not a `LazyColumn`, because zoom must apply to the whole continuous document with one coordinate space.
- Overlays (selection, search highlights, annotations being edited, form widgets) are drawn in Compose above the page bitmaps; committed annotations are rendered by the engine.
- Reading modes (night, sepia, custom) are one color matrix applied while drawing, on every API level, and pictures keep their colors by being drawn again unfiltered where the engine reports them (ADR 0025; a `RuntimeShader` was planned, but the matrix does all these modes need).

### 5.4 Editing and saving model

- **Session model:** opening a document creates an engine session with MuPDF journaling enabled; every edit is a named journal operation, giving unlimited undo/redo.
- **Crash safety:** the journal and a working copy are snapshotted to app-private storage periodically and on `onStop`, so edits survive process death and crashes; on next launch the user is offered recovery.
- **Save:**
  1. Write the new file to a temp file in app-private storage.
  2. Re-open the temp file in the engine and verify it parses and page count matches.
  3. Check the source's last-modified/size to detect external changes, ask before overwriting.
  4. Stream the temp file into the original URI (`"rwt"` mode); on failure, keep the temp file and offer "Save as".
  5. Read-only sources (email attachments, some providers) automatically get "Save a copy".
- **Incremental vs full save:** incremental save is used by default for signed documents (keeps existing signatures valid) and for speed on huge files; full rewrite with garbage collection is used for "Save optimized" and after redaction (redaction must never leave old content in earlier revisions).
- **Signed documents:** warn before edits that would invalidate a signature; allow annotation-only edits as incremental updates where the signature's permissions allow it.

### 5.5 Data stored on the device (complete list)

All in app-private storage, all deletable from Settings, none sent anywhere.

- Recent files list (URI, display name, last page, last opened time), unless history is disabled.
- Thumbnails cache (cache dir, size-capped).
- User bookmarks (when not written into the PDF).
- Settings.
- Saved handwritten signatures and imported certificates (encrypted).
- Imported fonts and OCR language files.
- Crash-recovery journals for unsaved edits.
- Local crash log (last N entries).

---

## 6. UX plan

### 6.1 Screens

1. **Home:** recents grid/list with thumbnails, favorites, "Open file", "Scan", "Create PDF from images", "Tools", granted folders.
2. **Viewer:** immersive by default, tap toggles top bar (title, search, overflow) and bottom bar (mode switcher: Read / Annotate / Fill & Sign / Edit / Organize).
   Side panel (tablet) or bottom sheet (phone) for thumbnails, outline, bookmarks, annotations, search results.
3. **Annotate toolbar:** tool palette, color/thickness/opacity presets, stylus-only drawing toggle, undo/redo.
4. **Fill & Sign:** field navigation bar, signature vault, digital signature flow.
5. **Edit:** add text, add image, redact (mark, review, apply), later text editing.
6. **Organize:** page grid with multi-select, drag to reorder, rotate, delete, extract, insert.
7. **Tools hub:** merge, split, compress, protect/unprotect, metadata, sanitize, watermark, page numbers, convert, OCR.
8. **Scanner:** capture, auto edge detection, review/crop/filter, reorder, save as PDF (optional OCR).
9. **Settings:** appearance, reading defaults, editing defaults (author name, save behavior), privacy (history, incognito, FLAG_SECURE, clear all data, JavaScript), OCR languages, fonts, storage usage, crash log.
10. **About:** version, source code link, license, third-party licenses, plain-language privacy statement, optional donation links (open in browser).

### 6.2 UX quality bar

- First page visible within 300 ms of opening a typical document on a mid-range phone.
- Every destructive action is undoable or confirmed.
- No modal dialogs where a snackbar with undo works.
- Clear unsaved-changes indicator, explicit Save plus optional autosave.
- Edge-to-edge, predictive back gesture, dynamic color with a well-designed fallback palette.
- Pixel-level review of every screen in light, dark, large font, RTL and tablet configurations.
  Emulator screenshots and screenshot-test output are reviewed on every UI change, and a physical device at each phase checkpoint.
- A short design spec (`docs/design.md`: spacing scale, typography, color roles, motion, component rules) is written in Phase 0 so that UI built over many tasks stays consistent.

---

## 7. Performance targets

| Metric | Target | Measured by |
|---|---|---|
| Cold start to home screen | < 500 ms on mid-range device | Macrobenchmark |
| Open to first page rendered | < 300 ms typical, < 1 s for 1,000-page files | Macrobenchmark + custom trace |
| Scroll jank | < 1% janky frames during fling | Macrobenchmark FrameTimingMetric |
| Search | First results < 500 ms, streams progressively | Benchmark test |
| Large files | 5,000 pages / 1 GB files open and scroll without OOM | Instrumented stress test |
| Editing | Undo, redo and the redraw after an edit within one frame (16 ms); 1,000-page and 1 GB files save incrementally and in full without OOM; a page with 10,000 annotations scrolls as smoothly as any | Macrobenchmark + custom trace, microbenchmark, instrumented stress test |
| Forms | A field filled in within one frame in the engine, its calculations included, and drawn within 100 ms even among 6,000 fields; a form of 10,000 fields fills in, scrolls and saves without OOM; marked fields scroll as smoothly as any page | Macrobenchmark + custom trace, microbenchmark, instrumented stress test |
| Signatures | A 1,000-page document signed, and its signature checked with what changed after it, within 500 ms each | Microbenchmark |
| Tools | A page moved, and the marks counted before a save, within one frame; every page of a 1,000-page document turned, or half of them deleted, within two; 1,000 pages split off, merged, compressed or redacted within a second in the engine; 5,000 pages and 1 GB organized, split and merged without OOM | Microbenchmark, instrumented stress test |
| Memory | Bitmap cache within ~40% of `memoryClass`, trims on `onTrimMemory` | Instrumented test |
| APK size | Target < 35 MB per ABI including core OCR language | Size report in the gates, fails on regression > 5% |
| Baseline Profiles | Shipped for startup and viewer paths | Macrobenchmark |

---

## 8. Testing strategy

### 8.1 Layers

1. **Unit tests (JVM):** ViewModels, reducers, tile math, coordinate transforms, save logic, with `FakeDocumentEngine`.
2. **Engine integration tests (instrumented and host):** real MuPDF against the corpus: open, render, search, annotate, fill, save, re-open.
3. **Round-trip interoperability tests (host):** every file the app writes in tests is validated by:
   - `qpdf --check` (structural validity),
   - rendering with PDFium (via `pypdfium2`), pdf.js (headless, Node), Poppler (`pdftoppm`) and Ghostscript, comparing against MuPDF output with a perceptual-diff threshold,
   - veraPDF for files that were PDF/A before editing (report whether conformance was kept),
   - a redaction verifier that extracts all text/images and asserts redacted content is gone.
4. **Screenshot tests:** Roborazzi (JVM) for components and screens in light/dark/RTL/large-font/tablet.
5. **E2E UI tests:** Compose UI test plus UI Automator (for the system file picker, share sheet, print dialog), run on Gradle Managed Devices for API 28, 30, 33, 35 and 37, phone, tablet and foldable profiles.
   AOSP images without Google services are the default, because that matches the app's no-GMS design and F-Droid users.
   Flows mirror real users: open from file manager, annotate, save, re-open in another app.
6. **Benchmarks:** Macrobenchmark and Microbenchmark suites on the emulators and real phones, checked against stored baselines.
7. **Fuzzing:** libFuzzer targets for JNI/IPC and stream adapters, nightly.
8. **Accessibility:** Accessibility Test Framework checks in UI tests, manual TalkBack passes each release.
9. **Exploratory testing:** every feature is driven on emulators (adb, UI Automator, screenshots, logcat, Perfetto traces), and a phase checklist is run on physical devices (see [13.3](#133-what-emulators-cannot-verify)).

### 8.2 Test corpus

- pdf.js test corpus and PDFium test files (many real-world edge cases).
- PDF Association PDF 2.0 example files.
- veraPDF and Isartor test suites (PDF/A).
- SafeDocs/Common Crawl PDF corpus samples (malformed real-world files).
- Curated set: government fillable forms, scanned books, huge technical manuals, CJK/Arabic/Hebrew/Indic documents, vertical text, encrypted files of every type, signed documents, files with layers, attachments, JavaScript, broken xref tables.
- Large files are stored outside git (a pinned, checksum-verified download) and fetched by `tools/corpus/fetch.py`.

### 8.3 Quality gates (all blocking)

- Android lint with warnings as errors, detekt, ktlint, clang-tidy for native code.
- All tests green, zero tolerated flaky tests (a flaky test is a bug and is fixed immediately, not retried).
- Manifest permission allowlist check, tracker scan, dependency verification.
- APK size and benchmark regression thresholds.
- Reproducibility check on release builds.

---

## 9. Build and release engineering

- **Repository:** GitHub (the `gh` CLI is already authenticated on the dev machine), MuPDF as a release vendored unmodified in `third_party/mupdf`, built from source.
- **Local first:** the development machine is the primary build and test box, where every gate runs (`scripts/check-all.sh`) before pushing.
- **No hosted CI** (decided 2026-12-13): nothing runs on GitHub; the gates, the corpus and the benchmarks run on the development machine and its emulators.
- **Reproducible builds:** pinned JDK, NDK, CMake and Gradle versions, `SOURCE_DATE_EPOCH`, deterministic native builds, no build timestamps or random IDs in resources, verified by building twice in different environments.
- **Signing:** Google Play signs what users install with an app signing key it keeps (Play App Signing); the publisher generates the upload key with `keytool`, chooses its password, and keeps both out of the repository and every build but the release script's.
  Two offline backups of the upload key; a lost upload key can be reset through Google Play's support.
  Release bundles are signed by the publisher running `scripts/build-release.sh` locally, which reads the key from environment variables and checks the bundle before upload (`docs/adr/0032-play-release.md`).
- **Versioning:** semantic versioning; `versionCode` rises by one with every upload, and each upload's commit and SHA-256 are recorded in `docs/releases.md`.
- **Release artifacts:** an app bundle (AAB) for Google Play, which delivers each device only its own CPU type's code (about 10 to 13 MB instead of 28 MB); its SHA-256 recorded with the release.
- **Changelog:** generated automatically from conventional commits.

---

## 10. Distribution

The app is published on **Google Play only** (2026-11-28).

| Channel | Requirements | Notes |
|---|---|---|
| **Google Play** | Developer account (one-time fee), privacy policy URL, Data safety form ("No data collected or shared"), target SDK requirements, 16 KB page alignment, app bundle (AAB) | The only channel |

F-Droid, GitHub releases and Accrescent were considered and left out; the app still meets F-Droid's rules (no proprietary dependencies, reproducible builds), so adding it later needs no change to the app.
Google's Android developer verification for apps installed outside Play does not affect a Play-only app; the Play Console account verifies the developer.

The store listing text, the screenshots (taken on emulators), the Data safety answers and the release notes live in the repository (`docs/STORE.md`, `store/`); the publisher submits them in the Play Console.

---

## 11. Legal and compliance

- **License:** AGPL-3.0-or-later for the app (required by the MuPDF choice), `LICENSE` file, SPDX headers in every source file, REUSE-compliant repository.
- **Third-party notices:** generated license screen (e.g. AboutLibraries plugin or a custom Gradle task) listing MuPDF, Tesseract, Leptonica, OpenCV, BouncyCastle, Noto fonts, AndroidX, and all transitive dependencies.
- **Privacy policy:** short, plain-language page stating nothing is collected, required by Google Play even for zero-data apps (`docs/PRIVACY.md`), hosted on the publisher's GN33 site (2026-11-28).
  The app's page and policy are `https://gn33.eu/papricot/` and `https://gn33.eu/papricot/privacy.html`, also entered in the Play Console and linked from the app's About screen.
- **Trademarks:** "PDF" may be used descriptively; avoid "Adobe", "Acrobat" and similar marks in the name, icon and listing.
  Search trademark databases for the final app name.
- **Export compliance:** the app uses standard encryption (AES for PDF encryption, CMS signatures); answer Play's export questions accordingly; open-source publication typically qualifies for the publicly available exemption, confirm for the publisher's jurisdiction.
- **Contributions:** a Developer Certificate of Origin (DCO) sign-off rather than a CLA, unless dual licensing is ever planned.
- **Original code:** nothing is copied from sources with incompatible licenses; any adapted snippet keeps its license notice.
- **Accessibility law:** follow EN 301 549 / European Accessibility Act expectations even if not strictly required.

---

## 12. Sustainability without ads or data

- No monetization inside the app.
- Optional donation links in About (Liberapay, Open Collective, GitHub Sponsors), opened in the browser, never shown as prompts.
- Optional grant applications (e.g. NLnet/NGI-style open-source privacy grants) to fund hard features like text editing and accessibility work.
- Keep infrastructure cost near zero: no servers, static website only.

---

## 13. How the project is built

### 13.1 Roles

- **The maintainer** does the engineering, the design and the documentation, and makes the decisions in [section 19](#19-open-decisions).
- **The publisher** (GN33) owns the accounts (GitHub, Google Play, the GN33 site), keeps the upload key and its password, submits releases, and runs the device checklist at each phase checkpoint.
  Every public action (a release, a store submission, the repository's visibility) is the publisher's.

### 13.2 Working method

- **Small tasks with acceptance criteria.**
  The roadmap is broken into a backlog of small tasks, each stating what done means and which tests prove it.
- **The repository is the memory.**
  What must persist lives in the repository: the ADRs in `docs/adr/`, the design spec in `docs/design.md`, and this plan.
- **Verify like a user.**
  Every UI change is exercised on an emulator: the build is installed, driven with UI Automator and adb, and its screenshots are inspected for layout and polish issues before the task is done.
  Every bug fix starts with a failing end-to-end reproduction.
- **Read the source, not memory.**
  MuPDF headers and Java bindings are in `third_party/mupdf`, and AndroidX sources are available through Gradle; real APIs are checked there and compiled early, so mistaken APIs fail in minutes instead of surfacing later.
- **Guardrails that catch drift.**
  Lint as errors, detekt, ktlint, Konsist architecture tests for module boundaries, benchmark thresholds, a reproducible build (`docs/adr/0005-quality-gates.md`).
  No gate is weakened, no test skipped and no threshold lowered to finish a task.
- **Phase checkpoints.**
  Each phase ends with a beta build checked on real phones with a device checklist; the next phase starts once its findings are fixed.

### 13.3 What emulators cannot verify

| Area | Why | How it is covered |
|---|---|---|
| Stylus pressure, latency, palm rejection | Emulators have no real stylus | Automated tests for stroke geometry and annotation output; checklist on a stylus device |
| Camera scanner quality | Emulator camera is synthetic | Tests on a corpus of photographed documents stored as test images; real documents scanned at the checkpoint |
| Real-device performance and thermals | Emulators run on the PC's CPU and GPU | Emulator Macrobenchmarks catch regressions; the benchmarks run on real phones at checkpoints (`scripts/phone-benchmarks.sh`) |
| Look in Adobe Acrobat and Apple Preview | Neither runs on Linux | Automated cross-checks with PDFium, pdf.js, Poppler and Ghostscript; a few saved files spot-checked in Acrobat and Preview per phase |
| Physical feel (touch targets, 120 Hz scroll, haptics) | Needs a hand and a real screen | Device checklist |
| TalkBack usability | Automated checks catch structure, not real usability | Accessibility Test Framework in UI tests; a TalkBack pass before each release |

### 13.4 Development machine

A Linux machine with KVM, 16 threads and 30 GB of memory builds everything and runs two or three emulators at once.
`scripts/doctor.sh` checks the whole setup: JDK 21, the Android SDK with NDK r30 and AOSP emulator images, qpdf, Poppler, Ghostscript and the other host validators.

---

## 14. What is needed

### 14.1 Hardware

- The development machine ([13.4](#134-development-machine)).
- A mid-range phone, a used low-end phone (2 to 3 GB RAM, Android 9 to 11) for honest performance numbers, and a used tablet with an active stylus for annotation testing.

### 14.2 Software and services (all free)

- Android SDK, NDK and emulator; JDK 21; Gradle (wrapper, pinned).
- Host validators: qpdf, Poppler, Ghostscript, `pypdfium2`, pdf.js, veraPDF, diffoscope.
- Tracker and FOSS checks: Exodus Privacy tracker signatures, F-Droid's `fdroidserver` scanner.
- GitHub repository.
- Hosted Weblate (free plan for libre projects) once translations start.

### 14.3 Specifications and references

- ISO 32000-2:2020 (PDF 2.0), available at no cost through the PDF Association sponsored access program.
- ETSI EN 319 142 (PAdES) for digital signatures.
- MuPDF documentation, its source in `third_party/mupdf`, and the official MuPDF Android viewer as a reference for binding usage.
- Android developer guides: SAF, isolated services, SharedMemory, Baseline Profiles, adaptive layouts, `androidx.ink`.

### 14.4 Assets

- App icon (adaptive and monochrome themed) as vector drawables; store feature graphic and screenshots captured on emulators.
- Tool icons from Material Symbols (Apache-2.0).
- Bundled fonts (Noto, OFL) and default stamps.
- Core OCR language data (Tesseract `tessdata_fast`: English plus a small set; others importable).

---

## 15. Roadmap and milestones

Sizes are given in backlog tasks, not engineer-weeks; counts are rough.

### Phase 0 - Foundations (about 15 to 20 tasks)

- Development environment: SDK components, AVDs, host validators, `scripts/doctor.sh`.
- Git and the GitHub repository; the backlog from this plan.
- License, REUSE headers, contribution guide, code of conduct.
- Gradle setup with convention plugins and version catalog.
- MuPDF built from source for all ABIs with hardening flags and 16 KB alignment.
- Verify MuPDF Java binding coverage (journal, redaction, signer callback, OCR) against the actual source; record gaps in an ADR.
- Isolated-process engine service spike: open file by FD, render a page into SharedMemory, crash-and-restart handling.
- `:core:engine-api` interfaces and `FakeDocumentEngine`.
- All quality gates: lint, tests, Konsist rules, permission allowlist, tracker scan, dependency verification, reproducibility check.
- Test corpus repository and the first round-trip validation job.
- `docs/design.md` design spec.
- **Exit criteria:** a debug app opens a PDF through the system picker and shows page 1 rendered in the isolated process, verified on an emulator; all gates green.
- **Checkpoint:** the debug APK on a real phone opens real PDFs.

### Phase 1 - Reader (about 35 to 45 tasks)

- Document canvas with continuous scroll, paging, dual page, zoom, tiled rendering, caches.
- Home with recents, open intents, password prompt, repair handling.
- Thumbnails, outline, go to page, links, search, text selection and copy.
- Night and sepia modes, remembered positions, bookmarks, properties, print.
- Settings, About, licenses, privacy screens, incognito, FLAG_SECURE.
- Baseline Profiles, Macrobenchmarks, first accessibility pass.
- **Exit criteria:** performance targets met on the emulator benchmark profile; public beta v0.1 candidate.
- **Checkpoint:** reading checklist and benchmarks on real phones, a TalkBack pass; the repository goes public with v0.1.

### Phase 2 - Annotations (about 30 to 40 tasks)

- Text markup, ink with `androidx.ink`, shapes, FreeText, notes, eraser, selection, move, resize.
- Annotation list, author setting, undo and redo through the journal.
- Save pipeline: atomic, incremental or full, verification, external change detection, crash recovery.
- Interop tests proving annotations render the same in PDFium, pdf.js, Poppler and Ghostscript.
- **Exit criteria:** v0.2 candidate; zero known data-loss bugs.
- **Checkpoint:** stylus checklist on a stylus device; open a few annotated files in Acrobat and Preview.

### Phase 3 - Forms and signatures (about 25 to 30 tasks)

- AcroForm filling with JavaScript in the isolated process, field navigation.
- Handwritten signature vault and placement.
- Digital signing with PKCS#12 and KeyChain, signature validation panel.
- **Exit criteria:** real-world government and tax forms in the corpus fill, calculate and save correctly; signatures validate with independent tools (`pyHanko` or `pdfsig` from Poppler).
- **Checkpoint:** fill and sign one real form; check a signed file in Acrobat.

### Phase 4 - Organize, document tools and 1.0 (about 30 to 40 tasks)

- Page organizer, merge, split, extract, insert, rotate, delete.
- Compress and optimize, protect and unprotect, metadata, sanitize, images to PDF, PDF to images.
- Add text with fonts, true redaction with search-and-redact.
- Store listing, privacy policy page, Play internal testing track build.
- **Exit criteria:** release candidate passes all gates and the full corpus.
- **Checkpoint:** full 1.0 checklist including a TalkBack pass; tag **v1.0**.

### Phase 5 - Scan, OCR, conversion (about 25 to 35 tasks)

- Camera scanner with OpenCV.
- OCR to searchable PDF through WorkManager, language management and import.
- Reflow mode, read aloud, PDF to text and HTML, other input formats.
- **Exit criteria:** v1.1 candidate.
- **Checkpoint:** scan and OCR a few real paper documents.

### Phase 6 - Advanced editing and power features (about 40 to 60 tasks, ongoing)

- Image add, move and replace; crop and resize pages; watermark; page numbers; outline editing.
- Multi-tab, multi-window, document compare, measurement tools, XFDF import and export, form field creation.
- Paragraph-level editing of existing text (research-heavy, see risks).
- **Exit criteria:** v1.2 and later incremental releases.

### Phase 7 - Continuous hardening (always on, intensified before each release)

- Corpus expansion from files users choose to attach publicly to issues.
- Fuzzing, sanitizer runs, dependency and MuPDF updates.
- Accessibility audits, translation updates.

Rough totals: about 135 to 175 tasks to v1.0, about 200 to 270 tasks for the whole plan.

---

## 16. Definition of done (every task)

- Acceptance criteria in the issue are met and proven by tests.
- Works in light and dark, phone, tablet and foldable, portrait and landscape, RTL, large font.
- Accessible with TalkBack and keyboard.
- Unit, integration and at least one E2E test; screenshot tests for new UI.
- Saved output passes the interoperability validators.
- No new lint warnings, no flakiness, benchmarks and APK size within thresholds.
- Strings translatable, no hard-coded text.
- Exercised on an emulator with screenshots inspected for pixel-level polish; covered on a physical device at the next checkpoint.

---

## 17. Risks and mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| Editing existing text is extremely hard (subset fonts lack glyphs, text is positioned glyph by glyph, no paragraph structure) | Users expect Word-like editing | Ship it last as "beta"; detect paragraph, redact original, re-typeset with the original font if glyphs exist, else the closest bundled font; be honest in the UI about fidelity |
| AGPL license lock-in | No permissive reuse | Accepted deliberately; engine abstraction keeps a PDFium path open |
| Native crashes or exploits from malicious PDFs | App crashes, security incidents | Isolated process, sanitizers, fuzzing, fast MuPDF updates |
| Out-of-memory on low-end devices with huge pages | Crashes | Tile-only rendering, bitmap pool, memory-class budgets, `onTrimMemory` handling, stress tests, checks on a low-end phone |
| Data loss on save (provider quirks, process death) | Loss of user trust | Temp file, verify, atomic replace, crash-recovery journal, tests with multiple document providers |
| XFA forms cannot be filled | Some government forms unusable | Clear explanation and suggested alternatives |
| Digital signature trust without network (no OCSP, CRL or TSA) | Validation shows "revocation unknown" | Precise status messages, manual import of CRLs and trust anchors |
| OCR quality on hard scans | Poor search results | OpenCV preprocessing (deskew, binarize), model choice, per-language import |
| Complex scripts in inserted text (Arabic, Indic shaping) | Broken added text | Per-script corpus tests, engine HarfBuzz layout where available, documented limits |
| Google Play policy changes | Listing problems | Minimal permissions, no restricted APIs; the app stays F-Droid-ready as a fallback channel |
| **Plausible but wrong code (invented APIs, subtle PDF spec errors)** | Hidden bugs | Read real sources in `third_party/mupdf`, compile early, tests written with the code, corpus and interop validators, code review |
| **Quality drift over hundreds of tasks** | Inconsistent UI and architecture | Locked gates, Konsist rules, screenshot baselines, periodic refactoring tasks in the backlog, phase checkpoints |
| **"Done" without real-device truth** | Bugs only users see | Device checklists at every phase; low-end phone and stylus tablet recommended |
| One maintainer | Project stalls if the maintainer is unavailable | Everything documented in the repository so any future maintainer can continue |

---

## 18. Documentation to produce

- `README.md`: what the app is, principles, screenshots, install links, build instructions.
- `ARCHITECTURE.md`: module map, engine process design, rendering pipeline, save pipeline.
- `docs/adr/`: architecture decision records (engine choice, isolated process, no network, min SDK, DI choice, binding gaps).
- `docs/design.md`: design spec for consistent UI.
- `PRIVACY.md`: the privacy policy, mirrored on the website.
- `SECURITY.md`: how to report vulnerabilities, supported versions.
- `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, translation guide.
- `docs/testing.md`: corpus, validators, how to add a regression file.
- `docs/release.md`: release checklist, signing procedure, store steps.

---

## 19. Open decisions

Decided on 2026-11-26:

| # | Topic | Decision |
|---|---|---|
| 1 | License and engine | **AGPL-3.0-or-later with MuPDF** |
| 4 | Min SDK | **28** (Android 9); target SDK 37 |
| 5 | Signature timestamps | **No network, absolute**: no TSA, OCSP or CRL requests |
| 7 | Hosting | **GitHub**, repository `papricot-pdf` |
| 8 | Repository visibility | **Public from the v0.1 beta** |
| 10 | Test devices | **A mid-range phone plus a used low-end phone and a used stylus tablet**, before the Phase 1 and Phase 2 checkpoints |

Decided on 2026-11-28:

| # | Topic | Decision |
|---|---|---|
| 2 | App name and package name | **"Papricot", package `eu.gn33.papricot`** (next to the publisher's other GN33 apps); renamed from "OpenLeaf PDF" on 2026-12-08, as other projects already used "OpenLeaf" |
| 3 | Distribution channels | **Google Play only** (section 10) |
| 11 | Privacy policy hosting | **On the publisher's GN33 site**: `https://gn33.eu/papricot/privacy.html` (section 11) |

Also fixed by these decisions: NDK pinned to **r30 (`30.0.16248370`)**, JDK 21 toolchain, AOSP emulator images for API 28, 30, 33, 35 and 37.

Decided on 2026-12-13:

| # | Topic | Decision |
|---|---|---|
| 12 | Continuous integration | **None hosted**: every gate runs locally in `scripts/check-all.sh`; no GitHub Actions |

Still open (no recommendation was made, decide by the stated time):

| # | Topic | Decide by | Notes |
|---|---|---|---|
| 6 | Bundled OCR languages | Start of Phase 5 | English is always included; a small set of others |
