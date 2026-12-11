# ADR 0010: Startup and opening: measured steps, nothing waits for the main thread

Status: accepted, 2026-11-28.

## Context

Opening a PDF from a file manager with the app not running took 623 ms to the first complete view on the phone emulator (ADR 0007), the slowest path users hit often.
`PLAN.md` section 7 asks for Baseline Profiles, and the Phase 1 backlog for starting the engine sooner and faster, for example with an app zygote.
Neither should be done without knowing where the time goes.

## Decision

- **Every step of opening is measured.**
  The app marks the steps of opening in system traces (`OpenTrace`): reading the file, starting and binding the engine, loading MuPDF, opening in the engine, reading page sizes, and the first view.
  The open benchmarks report each step's duration with `TraceSectionMetric` next to the gated times to display, so a slower open shows which step grew.
  Sections need Android 10 and cost nothing when no trace is recorded; since ADR 0014 the app's own sections use AndroidX tracing, which writes them on Android 9 too (the engine process's still need Android 10).
- **The open path never waits for the main thread.**
  When the app starts with a document, the main thread is busy drawing the first frame; the timeline showed opening idle for most of 200 ms although the engine process was up after 145 ms, because both the engine connection and the opened file were delivered on the main thread.
  The engine connection is now reported on a background thread (Android 10 and newer), and the ViewModel reads the file, opens it in the engine and reads the first page sizes on a background dispatcher; only showing the result happens on the main thread.
  The document is now open before the first frame is drawn (reading the file 195 -> 12 ms, binding the engine 195 -> 76 ms).
  Opening may be abandoned while it runs in the background, so the file and session belong to an `OpenResources` holder that closes whatever arrives after it was closed.
- **Nothing opened is lost to cancellation.**
  `openUninterruptibly` (`:core:engine-api`) runs blocking open work to its end and closes the result if the caller was cancelled meanwhile; storage and both engines use it.
  The pattern it replaces, `withContext(NonCancellable)` followed by a check, could not work: returning to a cancelled caller throws and drops the result.
- **A Baseline Profile ships with the app.**
  `BaselineProfileGenerator` records the code of a typical session (start, open a long document and a scan from another app, fling, zoom) against a `profiling` build without R8; `scripts/update-baseline-profile.sh` stores it in `app/src/main/baseline-prof.txt`, and the release build maps it through R8 itself.
  The isolated engine process cannot record profiles, so its modules list their packages in their own `baseline-prof.txt`.
  Android compiles the profiled code at install (`speed-profile`, checked on the device).
- **The paper's shadow is drawn from a small image.**
  Material's elevation shadows were the largest single cost of the first frames (see findings).
  `PaperShadow` computes the shadow of a small page once per screen density, as two layers fitted to Material's 2 dp shadow measured on screen (an even ambient shadow, and a light from above that falls below the page), and draws it around each page as nine slices: corners pixel for pixel, edges stretched along the page, where the shadow does not change.
  It is a hardware bitmap like the pages' images, so the GPU draws it the way it draws them.
  On screen it matches Material's shadow within a few levels of brightness out of 255 (compared pixel by pixel around every corner and edge).

## Alternatives considered

- **An app zygote for the engine process.** It saves loading MuPDF in each new engine process, but the engine is ready long before it is needed (145 ms after the app starts, while the first frame takes until about 280 ms), and loading MuPDF takes 12 ms; it would only shorten restarts after an engine crash.
- **Binding the engine in `Application.onCreate`.** Earlier than the activity by about 50 ms, which the timeline shows is not on the critical path, at the cost of starting the engine for launches that never open a document.
- **Gradients for the shadow.** Compose gradients cost even more than elevation shadows on the first frames (each kind compiles a shader of its own).
- **No shadow.** The fastest, but `docs/design.md` makes paper look like paper, and the image shadow costs almost nothing.

## Findings

- Cold open timeline before the changes (phone emulator, from the app process starting): activity created at 66 ms; the engine process up at 145 ms; the first frame drawn from 133 to 279 ms; reading the file and the engine connection both reported at 286 ms, waiting for that frame; open in the engine and page sizes 287 to 327 ms; first view complete at 589 ms.
- After moving the open path off the main thread, the remaining time is the first frames themselves: on the emulators every new kind of drawing compiles a software shader the first time, and the render thread took 100 to 150 ms per frame for the first three frames.
- **The Baseline Profile made no measurable difference on the emulators** (alternating runs with and without it: cold start 383 to 424 ms either way, cold open about 700 ms either way).
  The app's own code is small next to process start, the framework, Compose (whose own profile the app already had) and MuPDF's native code, and the emulators run on a fast x86 host.
  It is kept for real phones, where uncompiled code runs much slower than on the host, and costs nothing; the phone checkpoint will show its effect.
- **Material's elevation shadows were the largest single cost**: removing them cut the cold open by 107 ms on the phone emulator and 86 ms on Android 9.
  Shadows drawn with Compose gradients were slower still (775 ms against 677 ms), because each kind of gradient compiles a shader of its own the first time.
  The image shadow, in alternating runs against Material's: phone emulator 539 and 575 ms against 680 and 679 ms; on Android 9 it was first slower (875 and 887 against 814 and 820 ms), because a regular bitmap drawn next to the pages' hardware bitmaps needed another shader on the first frame with both (131 ms instead of 55 ms); as a hardware bitmap it takes 758 ms there (phone 599 ms).
- The measurements varied by up to 20% between sessions on this shared machine (an IDE running), so every comparison here alternates the variants within one session from fresh boots.
  During the day, two first-frame times failed the gate by a few percent; on the quiet machine they were back at their baselines, with every gate passing: cold open 500 ms on the phone emulator (baseline 623 ms) and 768 ms on Android 9 (baseline 837 ms).

- **Trade-off on Android 9:** the first frame of a warm open comes 18 to 28% later than before (vector drawing 102 against 80 ms, scan 106 against 87 ms, text 111 against 94 ms, median of three quiet runs, each within 9% of the others), while the complete view is as fast as before.
  Opening now runs alongside the first frame, which is still blank, instead of after it, and the two-core Android 9 emulator shares its CPU between them; the phone emulator shows no such effect.
  The baselines were stored with these values (within the tolerance); if they grow, lowering the priority of the background open work is the first thing to try.

## Consequences

- A slower open is diagnosed from the benchmark results alone.
- Changes to the code a user runs first are followed by `scripts/update-baseline-profile.sh`.
- Work that opens anything off the main thread goes through `openUninterruptibly` and an owner that can be closed at any moment.
