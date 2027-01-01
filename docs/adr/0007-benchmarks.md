# ADR 0007: Benchmarks with stored baselines gate every change

Status: accepted, 2026-11-27.

## Context

The app must be genuinely fast, and `PLAN.md` section 7 sets the targets: cold start under 500 ms, open to first page under 300 ms for typical files and under 1 s for 1,000-page files, under 1% janky frames, search results under 500 ms.
A target that is not measured on every change drifts, so speed needs the same treatment as correctness: automatic measurements and a gate that fails when something gets slower.
Automated runs have only emulators; real phones give real values at the phase checkpoints (`PLAN.md` section 13.3).

## Decision

- **Libraries**: androidx.benchmark 1.5.0, Macrobenchmark for whole-app measurements and Microbenchmark for engine operations.
  They are test-only and never part of the app; the androidx.benchmark Gradle plugin is not used, its two relevant settings are made directly.
- **What is measured is what users run.**
  The app gets a `benchmark` build type: the release build (same R8 shrinking and optimization), signed with the local debug key and profileable from the shell, never distributed.
  Engine microbenchmarks run as release (non-debuggable) instrumented tests, compiled ahead of time after install (`android.experimental.force-aot-compilation`).
  Debug builds run much slower and would measure the wrong thing.
- **Documents**: `tools/benchmark/make_documents.py` writes deterministic PDFs into the assets of `:benchmark:common` at build time, each standing for a kind of file people open: a 1,000-page text document, a 10-page scan (full-page JPEG images), three dense vector drawings (5,000 curves and 400 filled shapes per page), and, added later, a 100-page document with 10,000 annotations on one page (ADR 0048) a 10-page form of 60 text fields per page (ADR 0050), the same with 100 pages and a calculated total, and a 4-page expense form with 105 calculations (ADR 0056).
  Nothing binary is committed and nobody else's files are needed.
- **`:benchmark:startup`** (Macrobenchmark, a `com.android.test` module against `:app`):
  - `StartupBenchmark.coldStart`: launcher start with no document and no recent documents; `coldStartWith200Recents`: the same with the 200 recent documents the app keeps at most, seeded through the benchmark build's `SeedRecentsActivity` (ADR 0017).
  - `OpenDocumentBenchmark.openToFirstPage`: a view intent with a granted `content://` URI, as a file manager sends, until page 1 is drawn; cold (the app and the engine process start too) for the large text document, warm (the app is running, a new screen opens the file) for all three and for the 100-page form (ADR 0056).
  - Both report time to initial display and time to full display; the open benchmarks also report the duration of each step of opening, from the app's trace sections (ADR 0010).
    Only the times to display are gated.
    The app reports itself fully drawn (`ReportDrawnWhen`) when its screen is complete: the start screen, or page 1 drawn.
  - The documents come from a content provider in the test APK, backed by real files, so they reach the engine as file descriptors like files from a file manager.
    Macrobenchmark starts activities from the shell, which cannot pass the test APK's URI grants, so the test grants read access to the app directly.
- **`ScrollBenchmark.flingThroughTextDocument`** (added with the document canvas, ADR 0009): opens the 1,000-page document and flings down it three times and up once, with `FrameTimingMetric`.
  Before measuring it moves the document a little, which hides the system bars (2026-12-13): on the Android 9 emulator the first frames of a fling wait for the system's buffers (`dequeueBuffer`), and with the bars' change among them as many frames were slow as P90 counts, so P90 fell on either side of them from run to run (12 to 20 ms on the same code).
  The CPU time per frame (P50 and P90 of all frames) is gated against baselines; frame overrun is checked only against the jank target, on real devices (see the gate below).
- **`ThumbnailsBenchmark.flingThroughThumbnails`** (added with the thumbnails panel, ADR 0020): the same flings through the page thumbnails of the same document, gated the same way.
- **`OrganizeBenchmark.dragAPage`** (added with the organizer, ADR 0066): a page of the same document dragged over the others and held at the bottom edge while they scroll on, gated the same way.
  Its first pictures come less than 10 seconds after the ones before: after a longer pause, all graphics of the Android 17 emulator, the system's own too, stop for a second, and every frame after that waits for one more refresh (18 ms instead of 2, seen in its traces 2026-12-27).
- **`InkBenchmark.drawStrokes`** (added with ink, ADR 0040): opens the 1,000-page document and starts annotate mode (not measured), then draws six zigzag strokes across the first page with the pen, each becoming an annotation, gated as the flings are.
- **`FillBenchmark.typeIntoField`** (added with Fill & Sign, ADR 0050): opens `form-10.pdf` (ten pages of 60 text fields), starts filling and opens the first field (not measured), then types a line key by key, gated as the flings are, with a frame overrun target of 0 at P99 on the phone emulator, and of 8 ms on real devices (ADR 0056).
  `fillFieldsOfLargeForm`, `fillFieldsWithCalculations` and `flingThroughMarkedFields` (ADR 0056) fill in four fields with the Next button, with the app's trace section from leaving a field to its page drawn again (`fieldFilledAverageMs`, `fieldFilledMaxMs`), and fling through 6,000 marked fields.
- **`UndoBenchmark.undoAndRedo`** and **`AnnotatedScrollBenchmark.flingPastTenThousandAnnotations`** (added for editing, ADR 0048): undo and redo from the bar, with the app's trace section from an edit to the view drawn again (`editRedrawnAverageMs`, `editRedrawnMaxMs`, a 16 ms target), and flings past a page with 10,000 annotations.
- **`GoToPageBenchmark.goToPage900`** (added with page navigation, ADR 0014): opens the 1,000-page document (not measured) and goes to page 900 through the menu and the "Go to page" dialog.
  The app's trace section from the request to the view drawn (`goToPageFirstMs`) is gated against baselines and the 1 s target for 1,000-page files.
- **`ReopenBenchmark.reopenAtPage900`** (added with the remembered place, ADR 0018): opens the 1,000-page document where it was left, at page 900, with the same 1 s target.
  Every other benchmark opens a copy of its document the app has never seen (a new `copy` parameter in the URI), so it starts at page 1.
- **`SearchBenchmark.firstResults`** (added with search, ADR 0022): types a word that most pages have into the search of the 1,000-page document.
  The app's trace section from the change of the text to the first results (`searchFirstMs`) includes the 150 ms wait for more letters, and is gated against baselines and the 500 ms target.
- **`:benchmark:engine`** (Microbenchmark): opening the 1,000-page document, reading all its page sizes, page 1 of each document at phone width (1,080 pixels), a 512-pixel tile at 400% of the vector drawing, the text of a page, and searching 50 pages, without a match and with many (ADR 0022).
  Each runs through `RemoteDocumentEngine` (the isolated process the app uses) and through `MuPdfDocumentEngine` in-process, so the cost of the process boundary is visible.
  `saveOneAnnotationIntoLargeDocument` (added with saving, ADR 0036) saves the 1,000-page document with one annotation added: the engine writes it, opens what it wrote and checks it.
  Its target, 25 ms on the phone emulator, was set from its first measurement (9 ms there, 14 ms on Android 9).
  `EditBenchmark` (added for editing, ADR 0048) measures the first edit, an edit, undo, redo, an undo with the render of what it changed, and saving in full, each against one frame (16 ms) but the save (25 ms).
  `FormBenchmark` (added for forms, ADR 0056) measures opening a form of 6,000 fields, reading a page's fields, and filling in a field with and without calculations.
  `DocumentToolsBenchmark` (added for the tools, ADR 0082) measures what they do to the 1,000-page document: moving, turning and deleting pages, splitting, merging, compressing, looking for hidden data, and marking and redacting.
- **Gate**: `scripts/check-benchmarks.py` compares each metric's median with its baseline for that device in `benchmark/baselines.json`, and with the targets in the same file.
  A metric slower than its baseline by more than the tolerance fails; so does a median above a target, on any device.
  Every device with baselines must have results and every result must have a baseline, so a benchmark that did not run cannot pass.
  `realDeviceTargets` are targets only real hardware can measure: the jank target fails on real devices and is reported on emulators, whose software rendering decides frame deadlines rather than the app (ADR 0009, findings).
  A real phone is measured on its own with `scripts/phone-benchmarks.sh` (2026-12-10, the Phase 1 checkpoint): it runs `:benchmark:startup` there and checks only that device (`check-benchmarks.py --device`); phones keep no baselines, as they differ, so their results meet the targets alone.
  `--update` stores new baselines and refuses slower ones unless `--accept-slower REASON` is given, which records the reason in the file; baselines therefore only get slower on purpose and visibly.
  Faster results are reported, so improvements can be locked in.
  Drawing (`InkBenchmark`) is judged by its typical session (decided 2026-12-26): each percentile of the CPU time per frame is taken in every iteration, and their median is compared with the baseline.
  On Android 9 every frame of about one session in 25 waits for one more refresh of the screen, without a frame being dropped, and one such session in ten decided the P90 of all frames together (12.5 ms, where the other nine measured 5.8 to 6.3).
  Checked with results saved on Android 9: that run passes now, at 6.1 ms; frames 40% slower, one slow frame in seven, and six slow sessions of ten still fail.
  Up to five slow sessions of ten do not fail, so they are reported as `UNEVEN`: more than one in a run is worth a look.
  `--update --only REGEX` changes only the baselines whose metric key matches and keeps every other one as stored (added 2026-11-29, so re-measuring one noisy metric cannot quietly re-baseline the rest from a single run).
  `--update --runs` takes the median of several saved runs, and changes only the metrics whose runs all moved the same way from their baseline: a metric whose runs disagree has not reliably changed, and taking one lucky median would make a noisy metric's gate too tight (found 2026-11-28: the phone's warm text open ranged from 135 to 195 ms across three quiet runs).
- **Where it runs**: `scripts/check-all.sh --device` runs both modules on the connected emulators after the other device tests, deleting old results first, then runs the gate.
  It starts the emulators' processes again first (never touching a real device), because after the device test suite the Android 9 emulator launched activities two to three times slower until rebooted, while reinstalling the app did not help (found 2026-11-27: warm opens at 540 to 620 ms instead of 214 ms, back to 192 ms after a reboot), and because rebooting the guest is not enough: after hours of guest reboots the phone emulator's cold starts were 40% slower until its process was started again (found 2026-11-29: home 140 to 146 ms, 105 ms on a fresh process).
  They boot from cold (`-no-snapshot`, since 2026-12-03): until then the emulator saved its state when stopped and started from it again, so the worn session came back; Android 9 then grew from 1.4 GB to 8 GB within minutes and its slowest fling frames measured 50 ms instead of 11.5 ms, with a byte-identical release build.
  Then it measures one device at a time, setting each device's results aside before the next: the emulators share the host's one GPU, and measured together, Android 9's slowest fling frames waited on buffers for up to 17 ms (decided 2026-11-29; ADR 0015).
  The baselines are for `ol_phone_api37` and `ol_lowend_api28`; both must be running.
  Other devices, such as a real phone, are reported and checked against the targets without baselines.
- **Emulator caveats**: androidx.benchmark refuses to run on emulators unless told to (`suppressErrors=EMULATOR`, which also prefixes result names with `EMULATOR_`; the gate ignores the prefix).
- **Rendering**: since 2026-11-29 the emulators render with the host GPU (`scripts/start-emulators.sh`), and every baseline was stored again that day, all faster: cold start 293 to 102 ms on the phone emulator and 399 to 221 ms on Android 9, the cold text open 499 to 239 ms and 760 to 558 ms, fling frame CPU time at the median 9.5 to 2.0 ms and 12.5 to 5.4 ms; engine operations did not change.
  The fling's late frames now meet the jank target on the phone emulator (`frameOverrunMs` P99 -0.3 ms), but by too little to gate on a shared machine, so it stays a real-device target.
  Emulator results catch regressions; they are not the real speed of a phone.
  Microbenchmark's optional method-tracing pass is off: it adds minutes to every run.
- **Results folder**: both modules use a runner that first recreates the test app's external data folder through the app's own storage API (`BenchmarkOutput` in `:benchmark:common`), when the Android Gradle plugin puts results there.
  The plugin creates that folder with `adb shell mkdir`, which on Android 11 and newer leaves the app unable to write to it.

## Findings from the first runs

- **A real bug**: release builds could not open any PDF.
  R8 renamed and removed classes of MuPDF's Java bindings, which MuPDF's native code looks up by name, so the engine process failed on its first call ("The PDF engine stopped").
  All earlier device tests ran debug builds, which R8 does not touch.
  `third_party/mupdf-android/consumer-rules.pro` now keeps the bindings intact, and the open-document benchmark, which runs the release code, failed before the fix and passes after it.
- **A flaky benchmark, fixed**: about one run in five on Android 17 failed every startup benchmark with "Trace path must exist".
  Because the app could not write to the shell-created results folder, androidx.benchmark moved each trace there with the shell, and the app sometimes did not yet see the moved file.
  Recreating the folder as the app's own removes the shell move entirely; the logs of every later run show no shell move.
- Baselines are the medians of three runs (2026-11-27); the release build on the emulators, time to full display or time per operation:

  | Measurement | Phone emulator (Android 17) | Low-end emulator (Android 9) | Target |
  |---|---|---|---|
  | Cold start, no document | 317 ms | 409 ms | 500 ms |
  | Open from another app, cold, 1,000-page text | 690 ms | 932 ms | 1,500 ms (start plus open) |
  | Open, warm, 1,000-page text | 142 ms | 230 ms | 1,000 ms |
  | Open, warm, 10-page scan | 167 ms | 283 ms | 300 ms |
  | Open, warm, dense vector drawing | 430 ms | 511 ms | none (stress case) |
  | Engine: open the 1,000-page document | 0.5 ms | 1.4 ms | |
  | Engine: page 1 at phone width, text / scan / vector | 12 / 33 / 300 ms | 11 / 40 / 369 ms | |
  | Engine: 512-pixel tile at 400%, vector | 103 ms | 123 ms | |
  | Engine: search 50 pages | 67 ms | 109 ms | |

- **Noise**: with 20 iterations, run-to-run differences of the medians stayed under 7% for every engine operation and every time to full display; single iterations are sometimes several times slower when the host is busy, which the median absorbs.
  The tolerance is therefore 15% for engine operations and 30% for whole-app measurements.
  Targets are enforced on the phone emulator, which stands for a mid-range phone as `PLAN.md` section 7 asks; on the low-end emulator they are reported.
- **Where the time goes**: the process boundary costs 1 to 3 ms per page (the pixel copies listed in ADR 0004); opening from another app with nothing running spends most of its time starting the app and then the engine process, so starting the engine sooner and faster is the biggest single gain for opening files from a file manager.

## Consequences

- A change that makes a measured path slower fails `scripts/check-all.sh --device`, like a failing test.
- The benchmarks also prove on every run that the release build works end to end on Android 9 and Android 17.
- `check-all.sh --device` takes about 9 minutes longer.
- Follow-ups: memory and large-file stress tests (`PLAN.md` section 7).
