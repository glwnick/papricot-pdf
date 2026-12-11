# ADR 0004: MuPDF runs in an isolated service process

Status: accepted, 2026-11-26.

## Context

PDFs are untrusted input parsed by native C code (`PLAN.md` section 4.3).
A parser bug must not be able to read the user's files or crash the app.
The engine API (ADR 0003) was designed so that every call can cross a process boundary.

## Decision

`:core:engine-ipc` declares `EngineService` with `android:isolatedProcess="true"` in the `:engine` process.
That process runs under a fresh random UID with no permissions and no access to app files.
The app reaches it only through `RemoteDocumentEngine`, which implements `DocumentEngine`.

- **Documents in.**
  A `FileDescriptorSource` (`:core:engine-api`, a seekable descriptor such as one from the Storage Access Framework) is handed to the engine as a duplicate of the descriptor itself, so nothing is copied.
  Other sources are copied once into `SharedMemory`, which the engine maps read-only.
  Pipes are not seekable; `:core:storage` copies such content to a private file first.
  SELinux may forbid the engine from receiving some descriptors, and binder reports that like a dead process; if the engine still answers a ping, the file is copied into shared memory instead (found by the corpus test, ADR 0006).
- **Pixels out.**
  The app supplies a `SharedMemory` region per render, reused from a pool (ADR 0008).
  The engine maps it, renders into it and unmaps it; the app maps it read-only and returns it as `RenderedPixels`.
  The engine never keeps the region, and closing the result hands it back for reuse.
- **Cancellation.**
  Each render has a request id.
  Cancelling the caller sends a oneway `cancel(id)`, which aborts MuPDF through its cookie.
  The caller waits for the call to return and discards the result.
- **Errors.**
  Binder carries only a few exception types, and `ServiceSpecificException` is not public SDK API.
  Argument and state errors therefore cross as `IllegalArgumentException` and `IllegalStateException`.
  Engine failures travel as error codes in typed reply parcelables.
  An unexpected exception in the engine never escapes to binder, where it would crash the process.
  The app does not rely on any of this, because the engine is the untrusted side: an exception it should never send, or a reply of the wrong shape, is a damaged document, unusable parts (links, search hits, outline targets outside the document) are left out, and an outline ends at 64 levels.
  `HostileEngineTest` answers the app with such replies.
  Without memory left to share, the kept regions are given up first; if that does not help, a source counts as unreadable and a render as a stopped engine.
- **Crashes.**
  The client links to the service binder's death.
  Calls on a dead engine fail with `EngineDiedException`, and the next `open` unbinds and binds a fresh engine.
  An engine that dies while the app connects to it is reported at once, not after the 10 s a start may take.
  The death notice can arrive after a call has already failed, so the client also asks the kernel whether the binder is alive before reusing it; without that, an open right after a crash went to the dead engine (`EngineIsolationTest.openRightAfterACrashStartsANewEngine`, 30 crash-and-open rounds, failed before the fix).
  Measured on the emulators: a new engine serves the first document 100 to 115 ms after a crash on Android 17, and about 205 ms on Android 9.
- **Threading.**
  Binder threads block in `runBlocking` while `MuPdfSession` serializes access to each document on `Dispatchers.IO`.
  The connection timeout runs on `Dispatchers.IO`, so it is real time even under a test dispatcher.
- **Testing hook.**
  `crashForTesting()` sends SIGSEGV to the engine, like a native crash, and never replies.
  It works only in debuggable builds and throws `SecurityException` otherwise.

`MuPdfDocumentEngine` in `:core:engine-mupdf` is the in-process implementation that the service hosts.
It opens PDF files only; other formats MuPDF supports are added deliberately in a later phase.

## Verification

- `DocumentEngineContract` passes against `MuPdfDocumentEngine` (in-process) and `RemoteDocumentEngine` (isolated process), on Android 17 and Android 9.
- `EngineIsolationTest` checks four things.
  The engine process is isolated and has another UID.
  MuPDF's native library is mapped into the engine process and never into the app process; `NativeLibraryProbe` reads `/proc/self/maps` and the APK's zip directory to tell.
  A crash fails open sessions with `EngineDiedException`, and the next open works.
  Three crashes in a row recover too.
- Repeated runs were stable.

## Consequences

- A malicious PDF that takes over the engine process can read only the documents it was given, and cannot reach the network, app files or other apps.
- Each call costs a binder round trip, well below a millisecond, which is small next to rendering.
- The follow-ups for rendering speed (one pixel copy too many, pages loaded per call, tiles serialized, shared memory allocated per render) are done in ADR 0008.
- Text, search results and outlines travel in one binder transaction, limited to about 1 MB; page them if real documents come near that.
- A session the app forgets to close stays open in the engine until the engine process ends; `FakeDocumentEngine.assertNoLeaks` catches this in tests.
