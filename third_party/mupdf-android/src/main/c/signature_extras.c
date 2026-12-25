// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// What the app adds to a digital signature before MuPDF marks its field as signed (docs/adr/0059-digital-signing.md).
//
// MuPDF fills a signature's value in and marks the field at once, and whatever changes afterwards goes into another version
// of the file, behind the one the signature covers. The app puts what is to be added into the field first, under a key of
// its own, and here it goes where it belongs, at the last moment that is still part of the signed version.
//
// The linker sends MuPDF's call that marks the field here (--wrap in build.gradle.kts), so MuPDF stays unmodified.

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// The names --wrap gives the function and its replacement.
void __real_pdf_xref_store_unsaved_signature(fz_context *ctx, pdf_document *doc, pdf_obj *field, pdf_pkcs7_signer *signer);
void __wrap_pdf_xref_store_unsaved_signature(fz_context *ctx, pdf_document *doc, pdf_obj *field, pdf_pkcs7_signer *signer);

// A dictionary in the field: Value, whose entries go into the signature's value, and AP, the field's appearance if any.
#define EXTRAS "PapricotSigning"

void __wrap_pdf_xref_store_unsaved_signature(fz_context *ctx, pdf_document *doc, pdf_obj *field, pdf_pkcs7_signer *signer)
{
	pdf_obj *extras = pdf_dict_gets(ctx, field, EXTRAS);

	if (pdf_is_dict(ctx, extras))
	{
		pdf_obj *value = pdf_dict_get(ctx, field, PDF_NAME(V));
		pdf_obj *added = pdf_dict_gets(ctx, extras, "Value");
		pdf_obj *look = pdf_dict_get(ctx, extras, PDF_NAME(AP));
		pdf_obj *parent = pdf_dict_get(ctx, field, PDF_NAME(Parent));
		int i, n = pdf_dict_len(ctx, added);

		// MuPDF finds the signature in the file by the key after it, so those already there keep their places.
		for (i = 0; i < n; i++)
			pdf_dict_put(ctx, value, pdf_dict_get_key(ctx, added, i), pdf_dict_get_val(ctx, added, i));
		if (look)
			pdf_dict_put(ctx, field, PDF_NAME(AP), look);
		// A widget that is one of its field's several has no name of its own: the field holds the value too, as other apps
		// look for it there.
		if (!pdf_dict_get(ctx, field, PDF_NAME(T)) && pdf_is_dict(ctx, parent))
			pdf_dict_put(ctx, parent, PDF_NAME(V), value);
		pdf_dict_dels(ctx, field, EXTRAS);
	}
	__real_pdf_xref_store_unsaved_signature(ctx, doc, field, signer);
}
