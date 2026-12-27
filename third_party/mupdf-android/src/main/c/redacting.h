// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Takes what lies under marks out of a document's pages (docs/adr/0080-redaction.md); redactions.c calls it for the app.

#ifndef PAPRICOT_REDACTING_H
#define PAPRICOT_REDACTING_H

#include "cut_paths.h"

#include "mupdf/pdf.h"

// A bit for each letter a font drawn by content of its own can have.
#define LETTER_BYTES 32

typedef struct redaction redaction;

redaction *new_redaction(fz_context *ctx, pdf_document *doc);
void drop_redaction(fz_context *ctx, redaction *work);

// Takes what lies under the marks out of what the page draws, and paints each mark in its color, 0xRRGGBB, in its place.
void redact_page(fz_context *ctx, redaction *work, pdf_page *page, const area *marks, const int *colors, int count);

// Whether anything the annotation of the page draws lies under the marks.
int is_annotation_marked(fz_context *ctx, redaction *work, pdf_page *page, pdf_obj *annotation, const area *marks, int count);

// What was drawn from a mark's place with something else put there instead: pictures, forms, patterns.
int replaced_count(const redaction *work);
int replaced_number(const redaction *work, int at);

// The fonts drawn by content of their own that lost letters, and which.
int drawn_font_count(const redaction *work);
int drawn_font_number(const redaction *work, int at);
const unsigned char *lost_letters(const redaction *work, int at);

// The picture without what lies in the areas, which are in the square the picture fills, as an object of its own; or NULL if
// it cannot be read. It is shown with this width and height, in points.
pdf_obj *strike_picture(fz_context *ctx, pdf_document *doc, pdf_obj *picture, const area *areas, int count, float width, float height);

#endif
