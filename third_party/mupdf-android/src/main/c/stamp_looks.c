// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Writes the look of a stamp that has none into the file, as MuPDF shows it (docs/adr/0046-outline-stamps-flattening.md).
//
// MuPDF draws a stamp without a look of its own on screen, with its name or as "DRAFT", and keeps that apart from the document.
// Asked to write it into the document, it leaves a stamp alone whose name is not one of the standard's, if it has a look, which
// may be a picture. But it takes the one it drew itself for that look, so such a stamp was gone once it was flattened.
//
// The linker sends the call of pdf_annot_is_standard_stamp in pdf_update_appearance here (--wrap in build.gradle.kts), the only
// one there is, so MuPDF stays unmodified.

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// The names --wrap gives the function and its replacement.
int __real_pdf_annot_is_standard_stamp(fz_context *ctx, pdf_annot *annot);
int __wrap_pdf_annot_is_standard_stamp(fz_context *ctx, pdf_annot *annot);

int __wrap_pdf_annot_is_standard_stamp(fz_context *ctx, pdf_annot *annot)
{
	pdf_obj *look = pdf_dict_getl(ctx, pdf_annot_obj(ctx, annot), PDF_NAME(AP), PDF_NAME(N), NULL);
	return __real_pdf_annot_is_standard_stamp(ctx, annot) || pdf_is_local_object(ctx, pdf_annot_page(ctx, annot)->doc, look);
}
