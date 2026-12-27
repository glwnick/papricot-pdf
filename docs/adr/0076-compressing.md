# ADR 0076: Compressing

Status: accepted, 2026-12-26.

## Context

Documents are sent by mail and kept on phones, and many are far larger than they need to be: photos with four times the pixels anyone can see, scans packed badly, whole fonts for ten letters, the same logo on every page as an object of its own.
A reader wants to know how small a document gets before anything is written, and never to lose text.

## Decision

### Three levels

- **Lossless** draws every page with the very same pixels.
- **Balanced** gives pictures 150 pixels to the inch and JPEG quality 75.
- **Smallest** gives them 100 and quality 50.
- A picture shown much enlarged, with fewer than a third of the pixels a side should have, gets quality 90 at both, as what a JPEG spoils is enlarged with it.

At every level fonts keep only the letters used, equal pictures, font files and color profiles become one, objects nothing uses are left out, small objects are packed together, and everything is compressed as well as it can be.
Text is never made a picture.
Pictures of two colors, as most scanned letters are, keep every pixel at every level, as do those whose samples are numbers of colors.
A picture is made smaller only if it has at least a quarter more pixels than it needs where it is shown largest, and a JPEG is coded again only if that saves a tenth of it.
One that packs well without loss, such as a screenshot, stays without loss.

### A copy, not an edit

`DocumentSession.startCompressing` writes the document with its unsaved edits into a private file, and `Compression` works there on a document of its own.
The open document is not touched, the reader can stop at any time, and the journal does not hold every old picture.
What gets smaller is appended to that file whenever 32 MB of it wait, and the document is read again from there, so a scan of a thousand pages takes little memory.
The result then replaces the reader's file, or goes into a copy, as every save does (ADR 0036), and the document is opened again from it, as after a change of its protection (ADR 0074).
`DocumentRewrite` in the viewer does that for both.
A protected document stays protected with the same passwords; the reader is asked for one again when it opens.
A signed document asks first, as its signatures break.
A result that is no smaller is told and not saved.

### The estimate

Everything besides pictures is the same at each level and is really done before the first estimate; the size of the document without it is counted, not guessed.
Pictures are really encoded too, but not all: those with the same filters and colors get smaller alike, so of each kind some are taken, spread over their sizes, up to 48 million pixels together.
A document with fewer has an exact estimate.
The stated margin is 10 percent, or 4 KB in small files, which `CorpusCompressionTest` holds every corpus file to.

### Native code of the app's own

MuPDF can cut fonts (`pdf_subset_fonts`) and encode pictures again (`pdf_rewrite_images`), but neither can be used here, as documents would change:

- It misses letters in patterns, soft masks, Type 3 fonts and looks of annotations that are not shown now, and cuts widths of letters to whole numbers.
- It converts the colors of pictures, writes the content of every page again, and leaves soft masks as they are.
- Its full removal of equal objects (`garbage=3`) compares each with each, and brings together layers, fields and pages that only look equal.

So `third_party/mupdf-android/src/main/c` has three files of the app's own:

- `content_walk.c` goes through all content with a processor of its own, hidden layers too, and learns the letters used of each font and the size each picture is shown at.
  It cuts a font with MuPDF's own functions, reads the result back, and uses it only if every letter used has the same number, outline and width as before.
  If any content cannot be read, no font is cut and no picture gets fewer pixels.
- `pictures.c` encodes a picture's own samples, whatever their colors mean, so no color is converted.
  It reads them row by row, so only the JPEG being made is in memory.
  A JPEG whose own header says something else than its dictionary is left alone, as readers do not agree about it.
- `compressing.c` holds the functions `NativeCompression` calls; the only others the app has besides MuPDF's binding are those for font files (ADR 0078).
  MuPDF needs a context on each thread, and the binding keeps its own to itself, so the first one made is remembered through `--wrap` and each call works with a copy of it (`own_calls.c`).

They run only in the isolated engine process, as all of MuPDF does, and need no license entry: they are the app's own code under its license, and use only what MuPDF's library already brings.

## What was considered

- **As an edit with undo**, like removing hidden data: the journal keeps the old pictures in memory, and there is nothing to look at before it is saved.
- **JPEG 2000 or JBIG2 for the results**: smaller still, but MuPDF cannot write them, some readers are slow with them, and JBIG2 with loss has changed digits in scans.
- **Converting CMYK pictures to RGB**: smaller by a quarter, but print shops need them as they are.

## Consequences

- Nothing leaves a document but what no page uses; hidden layers and form fonts stay whole, as somebody may switch a layer on or fill in the form.
- PDF/A-1 knows no packed objects, so a document that says it is one is written without them.
- `CorpusCompressionTest` (`:core:engine-ipc`) compresses every corpus file, and `tools/corpus/check-compressed.py` looks at the results in Poppler, Ghostscript, PDFium and pdf.js.
- `compressing.pdf` (`tools/fixtures/make_compressing.py`) has a font of known letters in every awkward place and a picture of each kind.
