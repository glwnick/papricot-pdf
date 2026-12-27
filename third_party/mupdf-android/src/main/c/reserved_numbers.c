// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Numbers kept free stay free once an edit is made again (docs/adr/0047-interoperability.md).
//
// The app creates objects it never writes, whose numbers a document refers to without having them. Making an edit again,
// MuPDF takes every object the edit created for a written one, and then looks for these in the file, at a place before its
// start: the document could not be saved any more.
//
// The linker sends the calls of other files here (--wrap=pdf_redo in build.gradle.kts), so MuPDF stays unmodified.

#include "undone_resources.h"

// The names --wrap gives the function and its replacement.
void __real_pdf_redo(fz_context *ctx, pdf_document *doc);
void __wrap_pdf_redo(fz_context *ctx, pdf_document *doc);

void __wrap_pdf_redo(fz_context *ctx, pdf_document *doc)
{
	forget_added_resources(ctx, doc);
	__real_pdf_redo(ctx, doc);

	for (int section = 0; section < doc->num_incremental_sections; section++)
	{
		for (pdf_xref_subsec *part = doc->xref_sections[section].subsec; part != NULL; part = part->next)
		{
			for (int i = 0; i < part->len; i++)
			{
				pdf_xref_entry *entry = &part->table[i];
				// As pdf_create_object leaves an object that is not written yet.
				if (entry->type == 'n' && entry->ofs == -1 && entry->obj == NULL && entry->stm_buf == NULL)
					entry->type = 'f';
			}
		}
	}
}
