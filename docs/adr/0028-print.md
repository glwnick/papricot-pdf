# ADR 0028: Printing

Status: accepted, 2026-12-08 (Phase 1 item 22); what is sent changed on 2026-12-27 (Phase 4 item 21), as told below.

## Context

Phase 1 item 22 asks that documents print through Android's print framework, sending the original file where possible and rendered pages otherwise, with page ranges.
Android's print dialog (the print spooler, a system app) asks the app for a PDF through a `PrintDocumentAdapter`: first a layout (the page count), then the pages it needs, once for the preview and again for the job.
The spooler and the print services then read that PDF with their own parsers (the spooler with PDFium), outside this app's isolated engine process.

## Decision

### What is sent

- **The original file, when any reader shows it as the app does**: a PDF (the engine knows its version) that is not encrypted, was not repaired to open and is not edited, with nothing but links over its pages (`hasMoreThanPages`).
  The bytes go as they are, so the printout is the document itself, with its vector text and images at the printer's full resolution, and nothing is parsed in the app's process.
  The adapter reports every page written, and the spooler removes the pages the reader did not choose, as it does for every app that prints a file.
- **A copy made for the printer otherwise** (`DocumentPrinting.writeForPrint`): in it, annotations, what is filled into a form and the look of digital signatures are part of the pages, and it has no password.
  The printer's reader is Android's own, and it left annotations and filled fields out of the printout: on Android 9 all of them, on Android 17 those without a drawing of their own (`PrintEndToEndTest` showed it with files of other apps).
  The copy is as sharp as the document, so an encrypted, repaired or edited one now prints with its text as text too, where it used to be rendered.
  What is only for the screen stays off the paper: an empty place to sign, and a button that does not say it is to be printed.
  The engine writes the document into one private file, opens that, flattens it with the same code as the tools do (ADR 0046, ADR 0054) and writes it anew, without anything that was left out, into a second one, which it checks; the open document, its unsaved edits and undo steps are not touched.
  The copy is made once, when the print dialog first asks for pages, and goes when the dialog is done with it.
- **Rendered pages where no copy can be made**: a page too damaged to change, no room for the files, and any format other than PDF in the future.
  The engine renders only the pages asked for, and the app writes them into a new PDF of images, one page for each page at the page's own size.
- **Rendered pages are sharp on paper and light in memory**: each page renders at the printer's resolution (300 dpi at most, 300 dpi when the printer does not say) for the size it will have on the chosen paper, fitted to it unturned as the print dialog lays it out (the reader turns the paper with the dialog's orientation), so a poster printed on A4 is not rendered at poster size.
  A page renders in strips of at most 4 megapixels, each encoded as a JPEG (quality 90) and written at once, so a page never needs more than 16 MB of pixels, and a long document streams to the spooler instead of collecting in memory, as `android.graphics.pdf.PdfDocument` would (it keeps every page until it writes the file).
  Strips overlap by one pixel row, drawn in order, so no renderer shows a seam between them.
- **`ImagePdfWriter` writes that PDF**: a header, one image object per strip, a content stream and page object per page, then the page tree, catalog, cross-reference table and trailer.
  Writing a PDF is not parsing one, so it runs in the app's process; it never reads anything from the document.
- **Pages print in their own colors**: reading modes change how pages are drawn on screen (ADR 0025), not the document.
- **The document's restriction on printing is not enforced**, as the restriction on copying is not (ADR 0027): the reader has the file, and any other app would print it.
  The properties sheet still tells the reader about it.

- **The reader decides about annotations**: a document with comments, drawings, marks or attached files asks "Print the annotations too?" before the print dialog opens.
  Left out, they are deleted from the copy; form fields are printed either way, as they are the document's own.
  If that copy cannot be made, the print dialog says so, rather than printing what the reader wanted left out.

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
- A document whose pages have to be rendered makes a large file for the spooler, a few hundred megabytes for 300 pages; it is written page by page as the spooler asks.
- A copy needs twice the document's size in private storage for as long as the print dialog is open; a plain document without annotations or fields needs none.
- The copy of a protected document has no password, as what the print spooler is given never could have one; it stays in private storage, and one left by a stopped app is removed when the app starts.
- Annotations and fields print as the engine draws them on screen, whatever the printer's reader makes of them.

## Tests

- JVM: `DocumentPrintTest` (original or rendered for each kind of document, page ranges, zoom on paper, strips) and `ImagePdfWriterTest` (the file's structure and cross-reference offsets).
- Device, from outside the app (`:e2e`): `PrintEndToEndTest` prints through the real print dialog to a print service of the test app (`TestPrintService`), which keeps the PDF it receives, and checks its pages, each with its size and the mark that tells which page it is: of a plain and an encrypted document, of one with annotations, printed and left out, and of a filled form.
- Device: `DocumentPrintingContract` for every engine, `MuPdfDocumentPrintingTest` for signatures and buttons, `PrintAnnotationsTest` for the question and rendered pages, and `CorpusPrintingTest`, which writes the 437 corpus files with annotations or fields for a printer and compares their pages with what is shown.

## Alternatives considered

- **Always rendered pages**: simple, but blurs vector text and makes large files for documents any printer could take as they are.
- **Having the engine write a copy of the PDF** was put aside in Phase 1, as the engine could not save yet; it is what is done since Phase 4.
- **Rendering every document with annotations**: right too, but blurs the text of the whole document for one comment.
- **Extracting all pages into a new document** (ADR 0067) for the copy: leaves out the look of signatures, which copied pages must not have but a printout must.
- **`android.graphics.pdf.PdfDocument` for rendered pages**: keeps every page in memory until the file is written, which a long document on a low-end phone cannot afford.
- **`PrintHelper` from AndroidX**: prints bitmaps or nothing; it has no page ranges or original files.
