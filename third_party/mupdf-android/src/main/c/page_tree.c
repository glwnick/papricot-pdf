// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// The function of NativePageTree in :core:engine-mupdf: finds pages that would be lost when a document is written in full
// (docs/adr/0079-text-on-pages.md).

#include "own_calls.h"

#include "mupdf/pdf.h"

#define FN(NAME) Java_eu_gn33_papricot_core_engine_mupdf_NativePageTree_##NAME

// Deeper than any real tree, as in PageTree.
#define MAX_DEPTH 256

enum { ALL_READABLE, UNREADABLE, NO_TREE };

// Whether kid holds further pages, as MuPDF tells (pdf_lookup_page_loc_imp).
static int is_node(fz_context *ctx, pdf_obj *kid)
{
	pdf_obj *type = pdf_dict_get(ctx, kid, PDF_NAME(Type));

	if (type)
		return pdf_name_eq(ctx, type, PDF_NAME(Pages));
	return pdf_dict_get(ctx, kid, PDF_NAME(Kids)) && !pdf_dict_get(ctx, kid, PDF_NAME(MediaBox));
}

// Goes through the pages under node once; seen has the nodes gone through, so a loop, or a node listed twice, ends it.
static int look_under(fz_context *ctx, pdf_obj *node, pdf_mark_bits *seen, int depth)
{
	pdf_obj *kids = pdf_dict_get(ctx, node, PDF_NAME(Kids));
	int count = pdf_array_len(ctx, kids);
	int found = ALL_READABLE;
	int i;

	if (depth >= MAX_DEPTH || !pdf_is_indirect(ctx, node) || pdf_mark_bits_set(ctx, seen, node))
		return NO_TREE;
	for (i = 0; i < count; i++)
	{
		pdf_obj *kid = pdf_array_get(ctx, kids, i);
		int below = ALL_READABLE;

		if (is_node(ctx, kid))
			below = look_under(ctx, kid, seen, depth + 1);
		else if (pdf_is_indirect(ctx, kid) && !pdf_is_dict(ctx, kid))
			below = UNREADABLE;
		if (below == NO_TREE)
			return NO_TREE;
		if (below == UNREADABLE)
			found = UNREADABLE;
	}
	return found;
}

JNIEXPORT jboolean JNICALL FN(hasUnreadablePages)(JNIEnv *env, jobject self, jobject document)
{
	pdf_document *doc = pointer_in(env, document);
	pdf_mark_bits *seen = NULL;
	fz_context *ctx;
	int found = ALL_READABLE;

	if (!doc || !(ctx = begin_call(env)))
		return JNI_FALSE;
	fz_var(seen);
	fz_try(ctx)
	{
		pdf_obj *root = pdf_dict_get(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root));

		seen = pdf_new_mark_bits(ctx, doc);
		found = look_under(ctx, pdf_dict_get(ctx, root, PDF_NAME(Pages)), seen, 0);
	}
	fz_always(ctx)
		pdf_drop_mark_bits(ctx, seen);
	fz_catch(ctx)
		fz_report_error(ctx);
	end_call(env, ctx, 0);
	return found == UNREADABLE ? JNI_TRUE : JNI_FALSE;
}
