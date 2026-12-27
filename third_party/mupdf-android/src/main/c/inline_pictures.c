// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Keeps a picture inside a page's content readable for others when the content is written again (docs/adr/0080-redaction.md).
//
// MuPDF keeps of the picture's packed bytes only those it needed, which for LZW may leave out the code that ends them.
// PDFium looks for that code in what follows, and loses the rest of the page. So the packed bytes get room for one behind them,
// which readers pass over.
//
// The linker sends MuPDF's calls of pdf_load_inline_image here (--wrap in build.gradle.kts), so MuPDF stays unmodified.

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

fz_image *__real_pdf_load_inline_image(fz_context *ctx, pdf_document *doc, pdf_resource_stack *rdb, pdf_obj *dict, fz_stream *file);
fz_image *__wrap_pdf_load_inline_image(fz_context *ctx, pdf_document *doc, pdf_resource_stack *rdb, pdf_obj *dict, fz_stream *file);

// Two bytes hold the longest code there is, of 12 bits.
#define ROOM_FOR_A_CODE "  "

fz_image *__wrap_pdf_load_inline_image(fz_context *ctx, pdf_document *doc, pdf_resource_stack *rdb, pdf_obj *dict, fz_stream *file)
{
	fz_image *image = __real_pdf_load_inline_image(ctx, doc, rdb, dict, file);

	fz_try(ctx)
	{
		fz_compressed_buffer *packed = fz_compressed_image_buffer(ctx, image);
		if (packed && packed->buffer && packed->params.type == FZ_IMAGE_LZW)
			fz_append_string(ctx, packed->buffer, ROOM_FOR_A_CODE);
	}
	fz_catch(ctx)
	{
		fz_drop_image(ctx, image);
		fz_rethrow(ctx);
	}
	return image;
}
