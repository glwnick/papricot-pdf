# ADR 0047: Interoperability with other readers

Status: accepted, 2026-12-18 (Phase 2 task 13).

## Context

A file the app saves is read elsewhere: in Chrome and Edge (PDFium), Firefox (pdf.js), most Linux readers (Poppler), print pipelines (Ghostscript), and in MuPDF-based readers like the app itself.
An annotation that looks right in the app but wrong, or not at all, in the reader at the other end is lost work for the person who sent it.

Until now the corpus round trip (ADR 0006, ADR 0036) rendered with Poppler and Ghostscript only, with annotations hidden, so it proved that saving keeps pages intact, not that the annotations the app writes look the same elsewhere.
It also counted annotations without looking at them: a save that changed an annotation another app made would have passed.

## Decision

- **Four renderers besides MuPDF**: Poppler and Ghostscript from the system, PDFium through pypdfium2 5.15.2, and pdf.js 6.5.438 in Node 22.13 or newer, drawing on `@napi-rs/canvas` 1.2.1.
  Every renderer runs with its memory bounded, as it reads hostile files: 2 GB of address space, and for Node, whose engine reserves far more address space than it uses, 4 GB of writable memory (`RLIMIT_DATA`), which also counts the decoded images and the canvas that its heap option leaves out; at 2 GB pdf.js dropped a large image now and then, as its threads map far more than they use.
  `tools/interop/fetch.py` installs the last two into `~/papricot-interop` (or `$PAPRICOT_INTEROP`), outside the source tree: the pypdfium2 wheel is checked against its sha256 and unpacked, needing no pip; pdf.js is installed by `npm ci --ignore-scripts` from `tools/interop/package-lock.json`, whose integrity hashes npm checks.
  `fetch.py --verify` checks what is installed, and `scripts/check-all.sh` and `scripts/doctor.sh` run it.
  `tools/interop/render-pdfium.py` and `render-pdfjs.mjs` render pages to PGM or PPM files, as `pdftoppm` and Ghostscript do; pdf.js runs with `isEvalSupported` off and draws form fields as Firefox does; in `forms` mode PDFium draws them through its form filling, as Chrome does, and pdf.js from their appearances, as Firefox prints them (ADR 0050).
- **The round trip renders with all four** (`tools/corpus/roundtrip.py`).
  A renderer that draws none of the original's pages is left out for that file (some damaged files, which only Poppler and qpdf read in full); one that draws fewer of the written file's pages than of the original's fails it.
  Before, a renderer that drew fewer pages was compared only on those, and a renderer that failed silently let every copy pass.
  The self-test lays a drawing over page 1 (`qpdf --overlay` with a fixture page), which each renderer on its own must reject.
- **Every annotation of the original stays as it was** (`roundtrip.py --annotated`): each annotation of each page, with everything it refers to (its appearance streams decoded, actions, borders), but not its page, parent, pop-up or `/IRT`, which point elsewhere, must be on the same page of the written file, unchanged.
  Pages are never followed, as a link's destination names one: following them reached most of a linked document, its images decoded.
  Annotations that still reach more than 3,000 objects fail the check as too many to compare, rather than pass it.
  Numbers compare by value (MuPDF may write `1.0` as `1`) to four decimals, and objects compare by content, not by number, as a save may renumber them.
  The self-test adds a note next to one already there, which must pass, and changes the one there while adding another, which must fail.
- **One file per kind and option** (`InteropFilesTest` in `:core:engine-ipc`, samples in `InteropSamples`): through the isolated engine, as the app writes them, on a blank page from the corpus.
  Ink (pen, highlighter), the four text marks, shapes (outlined, filled, translucent, thick, clouds, polygons, polylines), lines with every ending, text boxes (filled, Hebrew, Arabic, Japanese, callout), notes with every icon and with replies, stamps (built in, dated, in Hebrew, PNG and JPEG pictures), and a page with flattened annotations: 47 files.
  Each is saved, opened again, and MuPDF's image of its page at 150 dpi saved next to it.
- **Other readers must draw them as MuPDF does** (`tools/interop/check-interop.py`, run by `scripts/check-all.sh --device` after the device tests): qpdf finds no problem in each file, and each renderer's image of its page is compared with MuPDF's.
  The page is blank, so every pixel more than 48 levels from white is the annotations'.
  At least 98% of MuPDF's drawing must lie within 2 pixels of the renderer's, and 98% of the renderer's within 2 pixels of MuPDF's: anti-aliasing and line widths differ by about that much.
  Inside both drawings, 2 pixels from their edges, the median difference of the channel furthest apart must be at most 24 levels.
  A median, as Ghostscript draws thin lines about a pixel heavier: the darker edges of a note's icon moved its mean color, though both match at 300 dpi.
  Drawings too thin to have such an inside (ink, lines, text marks, outlines, text) are compared by the median color of their strongest half, the pixels furthest from white, which leaves out the edges blended with the paper.
  The self-test checks pairs of files that differ (another shape, another color, another line ending, other words) against each other's MuPDF images, which every renderer must reject, while each passes against its own, and thin drawings against their MuPDF image with red and blue swapped.
- **References to objects a file does not have keep meaning nothing** (`DanglingReferences` in `:core:engine-mupdf`).
  MuPDF numbers new objects from the end of the file's cross-reference table, and some files refer to numbers past it, which mean nothing (PDF 2.0, 7.3.10).
  In the corpus's `pdfium/launch_action.pdf` a link's appearance is `8 0 R` while its objects end at 6: after a square was added, its appearance became object 8, and Poppler drew it over the whole page as the link's.
  Before the first operation that may add objects, the journal reads every object reachable from the trailer once and reserves free entries up to the highest number referred to beyond the table (within 10,000 of its end).
  MuPDF takes a reserved entry for a written object once an edit is made again after an undo, and could not save the document then: `reserved_numbers.c` keeps it free.
  Only reachable objects, as only they lead a reader anywhere: reading every number also loaded objects nothing uses, and one listed at a wrong place made MuPDF repair the whole file in the middle of the first edit (`DanglingReferencesTest`).
  That costs at most about 17 µs per object, once per document at its first edit (35 ms for the 2,004 objects of the 1,000-page benchmark document), objects that the save that follows loads anyway.

## Consequences

- Every kind of annotation the app writes, with every option that changes how it is drawn, is drawn alike in five engines; a change that writes something one of them reads differently fails the gate.
- The corpus round trip renders twice as many times; `check-saved.py` checks files in parallel, so the device gate grows by a few minutes.
- The machine needs Node 22.13 or newer, and the two downloads, which `fetch.py` makes once; their versions are pinned, and updating one means updating the version, the hash or the lockfile, and running the checks again.
- Annotations of other apps that the app's edit does not touch keep every byte of meaning; a save that changes one fails the corpus round trip, so the first case found (the dangling references) became a fix with a test that fails without it (`DanglingReferencesTest`).

## Verification

- `roundtrip.py --self-test`: 12 faithful rewrites pass, with and without a note added; truncated, rotated and shortened copies fail, and so do copies with no note or two, or with one more note and the existing one changed; a drawing over page 1 fails in each of Poppler, Ghostscript, PDFium and pdf.js.
- `check-interop.py` on the phone (API 37) and Android 9 emulators: the self-test rejects every planted difference in every renderer, and the 47 files are drawn alike in MuPDF, Poppler, Ghostscript, PDFium and pdf.js.
- Checking the annotations of the 3,744 corpus files saved earlier found two changes: `linearized_bug_1055.pdf`, where only `1.0` had become `1`, which the comparison now treats as equal, and `launch_action.pdf`, the dangling reference.
  `DanglingReferencesTest` builds a file with links whose appearances are the next free numbers, adds a square and saves: without the fix the links' appearances are the square's streams, with it they are none.
- The corpus round trip with all four renderers and the annotation check: 3,754 of the 3,755 files saved on each emulator pass; `pdfium/bug_455199.pdf` lists a content stream it does not have, which the written file keeps missing where the added square used to take its number, and qpdf calls that a warning in the original and an error in the written file (`roundtrip-known-differences.tsv`).
