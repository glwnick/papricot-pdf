# ADR 0056: Form performance

Status: accepted, 2026-12-24 (Phase 3 task 9).

## Context

Filling in a form has to feel as immediate as every other edit (`PLAN.md` section 7), in a page of a tax form as in a questionnaire of thousands of fields.
Only typing into a field was measured until now (`FillBenchmark.typeIntoField`, ADR 0050).
The largest form of the test corpus, the SF-86 with 6,194 fields in 43,741 objects, showed that something was slow: filling all its fields took 130 s on Android 9 and 280 s on Android 17 (ADR 0055).

Measured first, one of its fields took 104 ms on Android 17 and 12.6 ms on Android 9, once a few of its pages had been read, and reading the fields of a page took 106 and 12 ms.
A profile showed three causes:

- **MuPDF makes its table of objects one entry longer for every object it adds**, with `realloc`.
  Android 11 and later give a block of that size exactly the pages asked for and copy it whole to grow it: nearly 2 MB for each new object, of which one fill makes dozens.
  That was 79% of the time on Android 17; the allocator of Android 9 mostly grows such a block in place.
- **MuPDF draws the fields that have no drawing of their own again after each change of the document**, on every page it has loaded.
  The app changed the document once more after the fields were drawn, to delete which option was chosen before (`/I`), also from fields that had none: MuPDF's `delete` counts as a change either way.
- **The engine read every field of the form twice for each fill**, before and after its scripts, to find what they changed (ADR 0053), as soon as any field of the form had actions.
  In a form of 10,000 fields that took 200 ms on Android 9 and 270 ms on Android 17 (debug build).

## Decision

- **Large blocks grow with room to spare** (`third_party/mupdf-android/src/main/c/growing_realloc.c`).
  The linker sends MuPDF's calls of `realloc` to a small function of the app's (`--wrap=realloc`): a block of 128 KB or more that has to move takes a quarter more than asked, and the next ones grow in place, as `malloc_usable_size` says how much room there is.
  MuPDF itself stays unmodified; the source and the linker flag go in through its makefile's own variables (`ADD_SOURCE_FILES`, `MUPDF_EXTRA_LDFLAGS`).
  Memory never written to costs no RAM, so the room is free until used.
- **Nothing is deleted that is not there** (`PDFObject.forget`).
- **The form is read once for each fill, and only if scripts can reach other fields** (`FormStates`, `ScriptRunner`).
  They can when the form has a calculation order (`/CO`) or the field filled in has actions, its own or inherited, and the first time scripts are switched on, as the document's own scripts run then.
  What the fields said after one fill is kept to compare the next one with; undo, redo, any other edit, a fill without scripts and a form drawn whole (ADR 0055) forget it.
  A field that changed unseen would only be drawn once more than needed.
  The form's tree is walked once: later readings go straight to its objects.
- **The app's part is measured** from leaving a field to its page drawn with the new values, the trace section `Papricot.fieldFilled` (`FillMode.kt`).
- **Benchmarks** on two more documents (`tools/benchmark/make_documents.py`): `form-100.pdf`, 6,000 fields of which the last is a calculated total, and `expenses-4.pdf`, 100 expenses whose amounts and totals 105 scripts calculate:
  - `FormBenchmark` (`:benchmark:engine`, in process and across processes): opening the large form until the fields of its first page are known, reading a page's fields, filling in a field of a plain form, of the large one with the pages around it loaded, and of the one with calculations, and its first fill, which starts the scripts.
  - `FillBenchmark` (`:benchmark:startup`): four fields filled in one after the other with the Next button, in the large form and in the one with calculations (`fieldFilledAverageMs`, `fieldFilledMaxMs`), and flings through the large form with every field marked.
  - `OpenDocumentBenchmark` opens the large form too.
- **Targets** (`benchmark/baselines.json`, on the phone emulator):
  - One frame (16 ms) in the engine for reading a page's fields and for filling in a field, its calculations included; two (33 ms) in the form of 6,000 fields with a total; 50 ms for the first fill, which starts the scripts; 100 ms for opening the large form until its fields are known.
  - 100 ms on average from leaving a field to its page drawn with the new values, and 150 ms for the slowest of an iteration, the first, which reads the document's objects once (ADR 0047).
    The reader is in the next field by then, and sees the value they typed all along.
  - 300 ms for opening the large form to its first page, as for any typical file.
  - No late frames at P99 while flinging through marked fields, on real devices (ADR 0009); while typing into and filling in fields, at most 8 ms late (maintainer's decision, 2027-01-01).
    Measured on a phone for the first time then (Zenfone 10, Android 15, 60 Hz): 0.8 ms typing, 6.0 ms filling in the large form and 5.5 ms the one with calculations.
    Of 169 late frames in the traces of filling in, 127 had the touch animation of the Next button, which Android draws on its render thread, in the same refresh, so the app's picture waited for the next one, and in 40 the graphics chip was waking up from a pause (`QueueSubmit`, up to 15 ms).
    The app's own work took 11.4 ms at most in all but one of them.
- **A form of 10,000 fields** (`LargeFormStressTest` in `:app`, written by `StressDocuments.form`): opened from Downloads through the system picker, 300 fields filled in over 30 pages, flung through with every field marked and saved from the menu.
  The last fields take no longer than twice what the first do, the engine that opened the form saves it, the app's Java heap does not grow with it, and the file has the values and the total.

- **A cancelled render leaves nothing in use** (`MuPdfSession.displayListOf`), which the stress test above found.
  A render cancelled just after its page's display list was ready, and before it heard of it, lost the list with its use still counted, as flinging does now and then.
  The document was then never destroyed, and the engine kept it and its caches until its process ended: 18 MB after a form, 62 MB after a scan of 1 GB.
  The use now ends however the call does, which `CloseAndReleaseTest` checks for a cancellation at every step of a render.

## Consequences

- Every document gains from the first change, not only forms: any edit of a large document on Android 11 and later adds objects.
- The library has one source file of the app's own; an update of MuPDF needs nothing for it, unless its makefile drops the two variables.
- A form with calculations is still read whole after each fill, about 3 µs a field.
  Knowing which fields a script sets would need MuPDF to say so.
- The first change of a document reads all its objects once (ADR 0047), which takes 0.3 s in the SF-86, and happens while the reader types into the next field.

## Verification

Release speed, 2026-12-24, medians on the Android 9 and the Android 17 emulator, across processes where the engine is measured:

| Measured | Android 9 | Android 17 | Target |
|---|---|---|---|
| A field of the SF-86, before / after | 12.6 / 11.2 ms | 104 / 19 ms | - |
| The fields of a page of the SF-86, before / after | 11.9 / 5.6 ms | 106 / 4.3 ms | - |
| A field of a plain form | 2 ms | 1.2 ms | 16 ms |
| A field with calculations (105 scripts) | 13 ms | 11 ms | 16 ms |
| A field of the form of 6,000 fields with a total | 26 ms | 24 ms | 33 ms |
| From leaving a field to its page drawn, 6,000 fields | 56 ms | 51 ms | 100 ms |
| The same with 105 scripts | 33 ms | 27 ms | 100 ms |
| Opening the form of 6,000 fields | 234 ms | 219 ms | 300 ms |

The benchmarks that existed before and were run again (the engine's, opening, typing, undo and scrolling) stayed within their tolerance of the stored baselines, and the engine's edits got up to 31% faster.

- `CalculatedChangesTest`: a total is among the changes of each fill that changes it, also after an undo and after a fill without scripts, which fails when the reading kept is not forgotten.
- The scripts of the corpus forms leave the same values as pdf.js (`CorpusFormScriptsTest`, `check-scripts.py`).
- `LargeFormStressTest`, then `LargeDocumentsStressTest` in the same process: about 7 MB left in the engine with no document open.
