# ADR 0006: Public test corpus checked against qpdf, and a round-trip validator

Status: accepted, 2026-11-27.

## Context

`PLAN.md` section 8.2 asks for a corpus of real-world, broken and edge-case PDFs, and section 8.1 for a round-trip check of every file the app writes.
The engine parses untrusted input in native code, so the corpus must show that no file crashes or hangs it, and that it reads files the way other implementations do.
The app does not save files yet, so the round-trip check has to be ready and proven before saving arrives.

## Decision

- **Sets**: PDF Association PDF 2.0 examples, the veraPDF corpus, PDFium's test resources and qpdf's test files.
  That is 3,866 files and 208 MB, all under open licenses.
  The pdf.js real-world files were declined because their PDFs belong to their original authors.
- **Storage**: outside the project in `~/papricot-corpus` (or `$PAPRICOT_CORPUS`), never committed.
  `tools/corpus/sources.json` pins each set to a commit.
  The generated `manifest.json` records every file's git blob checksum, and `fetch.py` verifies each one.
  A separate corpus repository waits for git.
- **Oracle**: qpdf, an independent implementation, classifies each file as valid (with its page count), password-protected, repaired with warnings, or broken (`expectations.py`).
  Validator processes get a memory limit and a core limit of 1, so the pathological files cannot exhaust memory or open the system crash reporter.
- **Device test**: `CorpusEngineTest` opens every file through `RemoteDocumentEngine`, the way the app does.
  Valid files must open with qpdf's page count and render page 1, protected files must ask for a password, and nothing may crash or hang the engine.
  A hang is ended by crashing the engine on purpose after 30 seconds of real time.
- **Known differences**: explained differences live in `corpus-known-differences.tsv`, each with its reason.
  A new difference fails the test, and so does a listed one that no longer happens.
  Planting a missing entry and a stale entry made the test fail on both counts.
- **Round trip**: `tools/corpus/roundtrip.py ORIGINAL WRITTEN` requires three things.
  qpdf must find the written file no worse than the original.
  The page count must be unchanged.
  Up to 20 pages must render the same in Poppler and Ghostscript, within 2 gray levels on average.
  Its self-test rewrites 12 corpus files with qpdf, which must pass, and damages them by truncating, rotating a page and dropping the last page, which must each fail.
  PDFium and pdf.js renderers join when their packages are approved for download.
  They joined with `docs/adr/0047-interoperability.md`, which also adds a drawing over page 1 to the self-test's damages.

## Findings from the first runs

- All 3,866 files go through the isolated engine without a crash or hang, in about 30 seconds per emulator.
- **A real bug**: SELinux does not let the isolated engine receive some file descriptors (here shell files in `/data/local/tmp`; in real use, some other apps' shared files).
  Binder reports the refused transfer as `DeadObjectException`, so the app said "engine stopped" for a fine file.
  `RemoteDocumentEngine` now pings the engine and, if it is alive, copies the file into shared memory instead.
  `EngineIsolationTest.fileTheEngineMayNotReceiveIsCopiedInstead` reproduced the bug before the fix.
- Three explained differences, all in deliberately corrupt encryption test files: two with an owner key MuPDF rejects, one with a misspelled key length.
- qpdf 12.3.2 from Ubuntu crashes on one of qpdf's own test files (`xref-compressed-in-compressed.pdf`); it is classified as broken.

## Real forms (2026-12-20)

Forms are filled from Phase 3 on (`docs/adr/0049-forms-in-the-engine.md`), and the corpus's forms were small synthetic test files.
- **A fifth set, `forms`**: 18 real forms and signed documents from United States federal agencies, which are in the public domain (17 U.S.C. 105).
  They were chosen for what they exercise, each kind at least twice: calculations, number, date and special formats, validation scripts, comb fields, radio groups, many pages (up to 136), signatures and static XFA forms.
  The signed ones are public laws as the Government Publishing Office publishes them, certified with a DocMDP signature; agencies publish blank forms, never signed ones.
- **Pinned by archived copies**: agencies replace a form in place when they revise it, so each file lists its publisher's address and a copy in the Wayback Machine (an `id_` address, the original bytes), and the manifest records the archived copy's checksum.
  `fetch.py` tries each address in turn and takes the first with exactly that version.
- **Checked claims**: `tools/corpus/forms.py` reads with qpdf what each form exercises and fails if it differs from what `sources.json` lists, or if a kind has fewer than two forms; a wrong claim and a missing kind were each caught.
- **Fields reported**: `expectations.py` counts the shown widgets on each of the first ten pages of every file with a form (valid ones, and those with warnings, as half the real forms have only stale linearization hints), and `CorpusEngineTest` requires the engine to report as many; a count changed by one failed it.
  All 172 such files matched on the first run.

## Consequences

- Every engine or MuPDF change is checked against thousands of hostile and real files on both emulators.
- When saving arrives, every written file in the tests goes through `roundtrip.py`.
- The corpus must be fetched once per machine (`python3 -I tools/corpus/fetch.py`); `check-all.sh` verifies it.
