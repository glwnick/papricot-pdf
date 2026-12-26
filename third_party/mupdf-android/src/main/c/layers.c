// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Layers that come with inserted pages (docs/adr/0067-copying-pages-between-documents.md).
//
// MuPDF reads which layers a document has, and which are off, once, and shows any it learns of later. The app chooses
// the configuration READ_AGAIN, which is none of MuPDF's, once layers were added or taken back: they are read again then,
// as the document's own configuration has them.
//
// The linker sends the calls of other files here (--wrap=pdf_select_layer_config in build.gradle.kts), so MuPDF stays
// unmodified.

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

#define READ_AGAIN (-2)

// The names --wrap gives the function and its replacement.
void __real_pdf_select_layer_config(fz_context *ctx, pdf_document *doc, int config);
void __wrap_pdf_select_layer_config(fz_context *ctx, pdf_document *doc, int config);

void __wrap_pdf_select_layer_config(fz_context *ctx, pdf_document *doc, int config)
{
	// MuPDF's own calls come here too, the one while it reads the layers among them.
	if (config != READ_AGAIN)
	{
		__real_pdf_select_layer_config(ctx, doc, config);
		return;
	}
	pdf_drop_ocg(ctx, doc);
	doc->ocg = NULL;
	(void) pdf_read_ocg(ctx, doc);
}
