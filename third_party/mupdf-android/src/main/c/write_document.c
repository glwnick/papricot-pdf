// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Writing a document leaves it as it was (docs/adr/0036-saving.md).
//
// MuPDF takes a document it wrote for saved: it forgets which objects changed, so writing it again would leave the edits
// out, and it may add a step of its own to the edits that can be undone. The app goes on with a written file only once it
// has checked it, and signs copies of a document that stays open, so the document must stay as unsaved as it is.
//
// The linker sends the binding's calls of pdf_write_document here (--wrap in build.gradle.kts), so MuPDF stays unmodified.

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// The names --wrap gives the function and its replacement.
void __real_pdf_write_document(fz_context *ctx, pdf_document *doc, fz_output *out, const pdf_write_options *in_opts);
void __wrap_pdf_write_document(fz_context *ctx, pdf_document *doc, fz_output *out, const pdf_write_options *in_opts);

void __wrap_pdf_write_document(fz_context *ctx, pdf_document *doc, fz_output *out, const pdf_write_options *in_opts)
{
	pdf_write_options opts;
	pdf_journal *journal;
	int changed_sections, sections, old_style;

	// A signature is finished only by a save that counts as one, and that document is given up right after it.
	if (!doc || !in_opts || pdf_has_unsaved_sigs(ctx, doc))
	{
		__real_pdf_write_document(ctx, doc, out, in_opts);
		return;
	}

	// Writing in full is an operation, which would become a step to undo, and takes away those that could be redone. What it
	// does to the document is no edit: it brings its parts together, which is why the app never appends to it afterwards.
	if (!in_opts->do_incremental)
	{
		journal = doc->journal;
		changed_sections = doc->num_incremental_sections;
		sections = doc->num_xref_sections;
		doc->journal = NULL;
		fz_try(ctx)
			__real_pdf_write_document(ctx, doc, out, in_opts);
		fz_always(ctx)
		{
			doc->journal = journal;
			// Counted as saved, the changes would stay where an undo no longer reaches them.
			if (doc->num_xref_sections == sections)
				doc->num_incremental_sections = changed_sections;
		}
		fz_catch(ctx)
			fz_rethrow(ctx);
		return;
	}

	// MuPDF's own way of writing a document it goes on with. It still counts the changes as saved, which is put right below.
	opts = *in_opts;
	opts.do_snapshot = 1;
	journal = doc->journal;
	changed_sections = doc->num_incremental_sections;
	sections = doc->num_xref_sections;
	old_style = doc->last_xref_was_old_style;

	doc->journal = NULL;
	fz_try(ctx)
		__real_pdf_write_document(ctx, doc, out, &opts);
	fz_always(ctx)
	{
		doc->journal = journal;
		doc->last_xref_was_old_style = old_style;
		// Where writing stopped half way, as on a full disk, MuPDF leaves these as they were while it wrote.
		doc->xref_base = 0;
		doc->disallow_new_increments = 0;
		doc->save_in_progress = 0;
		// Unless MuPDF had to repair the document, which starts the list of sections again.
		if (doc->num_xref_sections == sections)
			doc->num_incremental_sections = changed_sections;
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}
