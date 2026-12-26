// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// What a dictionary has for a key whose bytes are no text (docs/adr/0067-copying-pages-between-documents.md).
//
// MuPDF's binding gives the keys of a dictionary as objects, but looks one up only by a string, and there is none for a name
// with other bytes than UTF-8: making it ends the process. The app asks for the entry at a place instead, as the name
// PLACE and the number, which no string from a file reaches here with a meaning of its own: it would only find another
// entry of the same dictionary.
//
// The linker sends the calls of other files here (--wrap=pdf_dict_gets in build.gradle.kts), so MuPDF stays unmodified.

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

#include <stdlib.h>

#define PLACE '\x01'

// The names --wrap gives the function and its replacement.
pdf_obj *__real_pdf_dict_gets(fz_context *ctx, pdf_obj *dict, const char *key);
pdf_obj *__wrap_pdf_dict_gets(fz_context *ctx, pdf_obj *dict, const char *key);

pdf_obj *__wrap_pdf_dict_gets(fz_context *ctx, pdf_obj *dict, const char *key)
{
	if (key == NULL || key[0] != PLACE)
		return __real_pdf_dict_gets(ctx, dict, key);
	// Null for a place there is none.
	return pdf_dict_get_val(ctx, dict, atoi(key + 1));
}
