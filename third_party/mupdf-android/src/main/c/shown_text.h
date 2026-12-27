// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Writes the text of content again without some of its letters, the others staying where they are.

#ifndef PAPRICOT_SHOWN_TEXT_H
#define PAPRICOT_SHOWN_TEXT_H

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// Whether the next letter shown, the one with this number in its font, is left out.
typedef int is_letter_gone_fn(fz_context *ctx, void *arg, int cid);

// Puts functions before those that show text in filter, one of MuPDF's sanitizing filters just made, until it is dropped.
// Filters are used one inside the other: the last one made is the first one dropped. Where the one around it draws what this one
// reads, as a form, is_part says so, and text begins as it is there.
void leave_out_letters(fz_context *ctx, pdf_document *doc, pdf_processor *filter, int is_part,
	is_letter_gone_fn *is_gone, void *arg);

#endif
