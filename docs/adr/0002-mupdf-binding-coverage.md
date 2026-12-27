# ADR 0002: Use MuPDF's official Java bindings; coverage verified against 1.28.6

Status: accepted, 2026-11-26.

## Context

`PLAN.md` relies on MuPDF features that must be reachable from Kotlin.
Writing our own JNI layer would be large, error-prone native code.
MuPDF ships official Java bindings (`com.artifex.mupdf.fitz`, JNI in `platform/java/jni/`), built by `:third_party:mupdf-android`.
This ADR records what was checked in the actual 1.28.6 source, not from memory.
Version 1.28.7 (vendored since 2026-12-27) changes nothing in the bindings but `StructuredText.search`, which no longer crashes (ADR 0022).

## Coverage found in the 1.28.6 bindings

| Plan need | Binding API | Status |
|---|---|---|
| Open from a file descriptor (isolated process) | `Document.openDocument(SeekableInputStream, magic)` | Available |
| Save to a file descriptor | `PDFDocument.save(SeekableInputOutputStream, options)` | Available |
| Save options (incremental, garbage collection, compression, encryption) | `PDFDocument.save(..., options)` option string | Available |
| Unlimited undo/redo | `PDFDocument.enableJournal`, `beginOperation`/`endOperation`, `undo`, `redo`, `canUndo` | Available |
| Crash recovery of unsaved edits | `PDFDocument.saveJournal`, `saveJournalWithStream` | Available |
| Rendering, tiles, cancellation | `DisplayList`, `AndroidDrawDevice`, `Cookie` | Available |
| Text extraction, selection, search | `StructuredText`, `Page.search` | Available |
| Outline read and edit, links | `Document.loadOutline`, `OutlineIterator`, `Page.getLinks` | Available |
| Annotations incl. ink and appearance streams | `PDFPage.createAnnotation`, `PDFAnnotation` (ink lists, colors, `update`) | Available |
| True redaction | `PDFAnnotation.TYPE_REDACT`, `PDFPage.applyRedactions` | Available |
| AcroForm filling with JavaScript | `PDFWidget`, `PDFDocument.enableJs` | Available |
| Digital signing | `PDFWidget.sign(PKCS7Signer, ...)`, `previewSignature` | Available; `PKCS7Signer` is implemented in Kotlin with BouncyCastle |
| Signature validation | `PDFWidget.verify`, `checkCertificate`, `checkDigest`, `incrementalChangeSinceSigning`, `PKCS7Verifier` | Available |
| Counting signature fields | `PDFDocument.countSignatures` | Not used: it walks every path through the field tree, two to the power of its depth when each field lists its child twice (half a minute for a 2 KB corpus file), so `FormFields` counts them visiting each field once |
| Page insert, delete, reorder, merge | `PDFDocument.insertPage`, `deletePage`, `rearrangePages`, `graftPage`, `PDFGraftMap` | Available |
| Page rotation and boxes (crop) | `PDFPage` box and rotation setters | Available |
| Text boxes with rich text and callouts | `PDFAnnotation.setDefaultAppearance`, `setRichContents`, `setCalloutPoint`, `setCalloutStyle`, `Story` | Available; `setRichDefaults` has no native method (it is `setRichDefault` in `pdfannotation.c`), so `/DS` is written through the annotation's dictionary (ADR 0042) |
| Notes, replies and review states | `PDFAnnotation.setIcon`, `setPopup`, the annotation dictionary (`/IRT`, `/State`, `/StateModel`) | Available; the binding has no getter or setter for `/IRT`, `/State` and `/StateModel`, so they are read and written through the annotation's dictionary, and pop-ups are removed from the page's `/Annots` directly, as `page.annotations` lists none (ADR 0043) |
| Moving, resizing, restyling and erasing annotations | `PDFAnnotation.setRect`, `setInkList`, `setVertices`, `setLine`, `setColor`, `setOpacity`, `getObject` (`/Rect`, `/CL`, `/RD`, `/AP`), `PDFObject.readStream` | Available; kinds whose look is kept (stamps, carets, attachments and text boxes only moved) are moved by mapping `/Rect` and `/CL` in the dictionary, a square or circle gets `/RD` of at least half its border before `setRect`, and the app's own ink outline is read back by parsing its appearance stream (ADR 0044) |
| Add text and images | `PDFDocument.addFont`, `addSimpleFont`, `addImage` | Available |
| Embedded files, layers, metadata, permissions | `PDFDocument` embedded-file and layer APIs, `Document.getMetaData`, `hasPermission` | Available; `hasPermission` reads every flag above bit 8 as denied (its result is cut to a `jboolean`), so the engine also reads `/P` (ADR 0027) |
| OCR to searchable PDF | `DocumentWriter` with the `ocr` format, `OCRListener` | Available in the API; needs a build with `USE_TESSERACT=yes` (planned for Phase 5) |

No gaps were found that require custom JNI code.

## Threading model (from `platform/java/jni/context.c`)

The bindings clone the base `fz_context` per thread (thread-local `pthread_key`), so calls from several threads are allowed.
A single document must still only be used by one thread at a time, so the engine serializes access per document.
Parallel tile rendering uses display lists created once per page and run on worker threads.

## Decision

Use the official bindings unmodified, wrapped by our own Kotlin implementation of `:core:engine-api` in `:core:engine-mupdf`.
No feature module touches `com.artifex.mupdf.fitz`.

## Consequences

- Upgrading MuPDF updates the bindings together with the engine.
- Any future gap is added as a small, separate JNI file of our own, never by patching vendored code.
- Enabling OCR adds Tesseract and Leptonica to the native build (larger APK); that cost is measured in Phase 5.
