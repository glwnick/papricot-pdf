# ADR 0001: MuPDF as the PDF engine, app licensed AGPL-3.0-or-later

Status: accepted (2026-11-26).

## Context

The app must read, annotate, fill, sign, redact, organize, optimize, encrypt and OCR PDFs on-device, with no network access and no feature limits.
The options compared in `PLAN.md` section 3 were MuPDF, PDFium, PDFBox-Android, androidx.pdf and pdf.js.

## Decision

Use MuPDF, built from source, as the only PDF engine.
License the app under AGPL-3.0-or-later, as MuPDF's open-source license requires.
Keep MuPDF behind `:core:engine-api` so that the rest of the app never depends on it directly.

## Consequences

- One engine covers rendering, annotations with appearance generation, forms with JavaScript, true redaction, page manipulation, encryption, optimization, journaled undo/redo and Tesseract OCR.
- Every release must publish its complete source code.
- Closed-source forks are impossible without a commercial MuPDF license.
- MuPDF security updates must be tracked and shipped promptly (see `third_party/README.md`).
- Switching engines later is possible because of the abstraction, but costly; PDFium plus extra work is the documented fallback.
