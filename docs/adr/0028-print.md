# ADR 0028: Printing

Status: accepted, 2026-12-08 (Phase 1 item 22).

## Context

Phase 1 item 22 asks that documents print through Android's print framework, sending the original file where possible and rendered pages otherwise, with page ranges.
Android's print dialog (the print spooler, a system app) asks the app for a PDF through a `PrintDocumentAdapter`: first a layout (the page count), then the pages it needs, once for the preview and again for the job.
The spooler and the print services then read that PDF with their own parsers (the spooler with PDFium), outside this app's isolated engine process.

## Decision

### What is sent

- **The original file, when any reader can take it as it is**: a PDF (the engine knows its version) that is not encrypted and was not repaired to open.
  The bytes go as they are, so the printout is the document itself, with its vector text and images at the printer's full resolution, and nothing is parsed in the app's process.
  The adapter reports every page written, and the spooler removes the pages the reader did not choose, as it does for every app that prints a file.
- **Rendered pages otherwise**: an encrypted file (the spooler and many print services cannot open it, and one opened with a password must not leave the app still needing it), a damaged file that the engine repaired (other parsers may fail on it or show it differently), and any format other than PDF in the future.
  The engine renders only the pages asked for, and the app writes them into a new PDF of images, one page for each page at the page's own size.
- **Rendered pages are sharp on paper and light in memory**: each page renders at the printer's resolution (300 dpi at most, 300 dpi when the printer does not say) for the size it will have on the chosen paper, fitted to it unturned as the print dialog lays it out (the reader turns the paper with the dialog's orientation), so a poster printed on A4 is not rendered at poster size.
  A page renders in strips of at most 4 megapixels, each encoded as a JPEG (quality 90) and written at once, so a page never needs more than 16 MB of pixels, and a long document streams to the spooler instead of collecting in memory, as `android.graphics.pdf.PdfDocument` would (it keeps every page until it writes the file).
  Strips overlap by one pixel row, drawn in order, so no renderer shows a seam between them.
- **`ImagePdfWriter` writes that PDF**: a header, one image object per strip, a content stream and page object per page, then the page tree, catalog, cross-reference table and trailer.
  Writing a PDF is not parsing one, so it runs in the app's process; it never reads anything from the document.
- **Pages print in their own colors**: reading modes change how pages are drawn on screen (ADR 0025), not the document.
- **The document's restriction on printing is not enforced**, as the restriction on copying is not (ADR 0027): the reader has the file, and any other app would print it.
  The properties sheet still tells the reader about it.

### In the viewer

- **"Print…" in the viewer's menu**, after the zoom commands and before "Properties", opens Android's print dialog with the document's name as the job's name (with ".pdf" added if it lacks it, since the spooler uses it as a file name when saving as PDF).
  The item is missing on devices without printing (`PackageManager.FEATURE_PRINTING`).
- **`DocumentPrint` decides and writes**: whether the original can go, the pages a request covers, the zoom for a page on the chosen paper, and the strips; this logic is plain Kotlin with JVM tests.
  `DocumentPrintAdapter` connects it to the print framework: work runs off the main thread, stops when the dialog cancels a write, and ends with the dialog.
- **The original is read through the document's `OpenResources`, a chunk at a time under its lock**: a document closed while a print job is written fails the job instead of reading a descriptor number that may by then belong to another file.
- **Errors go to the print dialog**, which shows them: a page too damaged to render ("Page 4 is damaged and can’t be printed."), the engine stopping, or a file that can no longer be read.

## Consequences

- Readers get the printout their printer would make from the file itself whenever that is safe, and a faithful raster otherwise.
- Rendered printouts lose vector sharpness and selectable text; 300 dpi is the usual resolution of office printers, and text at that resolution reads as printed text.
- A 300-page encrypted document makes a file of a few hundred megabytes for the spooler; it is written page by page as the spooler asks.
- Annotations print as the engine draws them on screen in rendered printouts, and as the printer's parser draws them in original ones.

## Tests

- JVM: `DocumentPrintTest` (original or rendered for each kind of document, page ranges, zoom on paper, strips) and `ImagePdfWriterTest` (the file's structure and cross-reference offsets).
- Device, from outside the app (`:e2e`): `PrintEndToEndTest` prints through the real print dialog to a print service of the test app (`TestPrintService`), which keeps the PDF it receives, and checks its pages: the original file's bytes for a plain document, and for an encrypted one a chosen range of rendered pages, each with its size and the mark that tells which page it is.

## Alternatives considered

- **Always rendered pages**: simple, but blurs vector text and makes large files for documents any printer could take as they are.
- **Having the engine write a decrypted or repaired copy of the PDF**: vector quality for every document, but it needs saving in the engine (Phase 2), leaves a decrypted copy of a protected document for other parsers, and a repaired file may still trouble them.
- **`android.graphics.pdf.PdfDocument` for rendered pages**: keeps every page in memory until the file is written, which a long document on a low-end phone cannot afford.
- **`PrintHelper` from AndroidX**: prints bitmaps or nothing; it has no page ranges or original files.
