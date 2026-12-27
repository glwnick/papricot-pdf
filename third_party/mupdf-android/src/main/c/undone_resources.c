// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// What an undo takes away is not taken for still there (docs/adr/0035-editing-in-the-engine.md).
//
// MuPDF remembers the fonts, pictures and color spaces it added to a document, to add none of them twice, by the numbers of
// their objects. An undo, a redo or an operation given up takes such objects away or brings others back under their numbers,
// and MuPDF went on referring to them: a picture placed again after an undo was not in the document. So it forgets them then,
// and adds what is used next anew.
//
// The linker sends the calls of other files here (--wrap in build.gradle.kts), so MuPDF stays unmodified. A redo is made in
// reserved_numbers.c.

#include "undone_resources.h"

// The names --wrap gives the functions and their replacements.
void __real_pdf_undo(fz_context *ctx, pdf_document *doc);
void __wrap_pdf_undo(fz_context *ctx, pdf_document *doc);
void __real_pdf_abandon_operation(fz_context *ctx, pdf_document *doc);
void __wrap_pdf_abandon_operation(fz_context *ctx, pdf_document *doc);

void forget_added_resources(fz_context *ctx, pdf_document *doc)
{
	if (doc == NULL)
		return;
	pdf_drop_resource_tables(ctx, doc);
	// MuPDF does that only as it closes a document, and leaves these as they were.
	doc->resources.colorspaces = NULL;
	doc->resources.fonts = NULL;
	doc->resources.images = NULL;
}

void __wrap_pdf_undo(fz_context *ctx, pdf_document *doc)
{
	forget_added_resources(ctx, doc);
	__real_pdf_undo(ctx, doc);
}

void __wrap_pdf_abandon_operation(fz_context *ctx, pdf_document *doc)
{
	forget_added_resources(ctx, doc);
	__real_pdf_abandon_operation(ctx, doc);
}
