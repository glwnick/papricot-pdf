# 82. Performance of the tools

Date: 2026-12-27

## Status

Accepted

## Context

The tools of this phase work on whole documents: they move pages, split, merge, compress and redact.
Section 7 of `PLAN.md` had no targets for them, nothing measured them on every change, and nobody had tried them on 5,000 pages or a gigabyte.

## Decision

### Measured on every change

`DocumentToolsBenchmark` runs each tool on the 1,000-page document, in the isolated engine and in process, with baselines and targets in `benchmark/baselines.json`.
`OrganizeStressTest` and `MergeStressTest` drive the real app on 5,000 pages and on a 1 GB scan, on Android 9 with little memory too.
They require that the engine is never started again, that the app's Java heap does not grow with the document, and that a change of every page shows within 5 seconds.

### What they found

- **Turning many pages took time that grew with the square of their number.**
  `PageTree.numbers` made a list of all page numbers, and turning asked for it once a page; now each page keeps its number (`numberOf`).
  Turning 1,000 pages went from 123 ms to 10 ms, and 5,000 pages in the app from 14 to 21 seconds to about one.
- **Every save read each page with marks on it**, to count the titles that repeat what is under them, though it only asks whether there are marks.
  The titles are now counted only when they are asked for (`pendingRedactions(withTitles)`), and the pages are read only if there are titles.
- **A page's letters came one at a time.**
  MuPDF's binding calls back for each letter, with four new objects each time.
  `NativeLetters` (`page_letters.c`) fetches the codes and the corners of all letters as two arrays, for text selection too.
- Two older operations had become slower on the way, seen by measuring 0.3.5 and this code one after the other: filling in a field by 12 to 30%, and saving a document of 1,000 pages in full by 15%.
  Each edit looked through all steps before it for what a save must leave out, so `JournalSteps` now keeps that with every step.
  The look for pages that cannot be read, which a save in full would lose, went through the binding for every page, and is now one call (`page_tree.c`).
  Filling in a field is as fast as before again, and the save 3 to 8% slower, for a check it did not make then.
  It was compared with the old reader on 8,542 readings of pages of the test corpus on both emulators, without a difference.
- **A page under marks was read twice**, once as drawn and once with the words that stand for its letters (`/ActualText`).
  Both are still asked for, but the letters of the second are looked at only if its text is another.
- **Deleting a page with links while it was on screen ended the app** (ADR 0065).

### Numbers

Medians in the isolated engine on the emulators, and the target on the phone emulator:

| What | Android 17 | Android 9 | Target |
|---|---|---|---|
| Move a page, and back | 7 ms | 12 ms | 16 ms |
| Turn 1,000 pages | 10 ms | 11 ms | 33 ms |
| Delete 500 pages, and undo | 11 ms | 17 ms | 33 ms |
| Write 500 pages as a file | 102 ms | 178 ms | 300 ms |
| Merge 2,010 pages | 346 ms | 694 ms | 1 s |
| Compress 1,000 pages of text | 154 ms | 197 ms | 500 ms |
| Compress 2 scanned pages | 321 ms | 384 ms | 1 s |
| Look for hidden data | 9 ms | 14 ms | 33 ms |
| Mark 100 pages | 41 ms | 43 ms | 100 ms |
| Count the marks | 2 ms | 4 ms | 16 ms |
| Find the titles that repeat them | 932 ms | 1,581 ms | 1.5 s |
| Redact 100 pages | 243 ms | 281 ms | 500 ms |

In the app, with the way through the screens:

| What | Android 17 | Android 9 |
|---|---|---|
| Split 5,000 pages into four files | 3.8 s | 1.9 s |
| Split a 1 GB scan into four files | 12.4 s | 17.4 s |
| Largest engine process (PSS) | 148 MB | 250 MB |

## Consequences

- A tool that walks all pages must not ask `PageTree.numbers` inside a loop.
- Whatever reads the letters of many pages goes through `TextLayoutReader`, never through `StructuredText.walk`.
- A new tool gets a benchmark and a target here, and a place in the stress tests if it writes whole documents.

## Alternatives

- Reading fewer letters by asking MuPDF only for the marked areas: MuPDF cuts words at the edge of an area by another rule than the one redaction uses, so a title could be missed.
- A target for whole flows in the app: the system's picker and the emulator's disk decide most of that time.
