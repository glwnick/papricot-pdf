// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// The functions of NativeJournal in :core:engine-mupdf: changes a document for a while (docs/adr/0079-text-on-pages.md).
//
// An operation that is given up leaves the document as it was, but MuPDF drops the steps that could be made again with the
// first change of any operation. So such a change is written into a journal of its own, and the document's is put back.

#include "own_calls.h"

#include "mupdf/pdf.h"

#include <stdint.h>

#define FN(NAME) Java_eu_gn33_papricot_core_engine_mupdf_NativeJournal_##NAME

JNIEXPORT jlong JNICALL FN(setAside)(JNIEnv *env, jobject self, jobject document)
{
	pdf_document *doc = pointer_in(env, document);
	pdf_journal *journal;
	fz_context *ctx;
	int failed = 0;

	if (!doc || !(ctx = begin_call(env)))
		return 0;
	journal = doc->journal;
	doc->journal = NULL;
	fz_try(ctx)
		pdf_enable_journal(ctx, doc);
	fz_catch(ctx)
	{
		doc->journal = journal;
		failed = 1;
	}
	end_call(env, ctx, failed);
	return (jlong)(intptr_t)journal;
}

JNIEXPORT void JNICALL FN(putBack)(JNIEnv *env, jobject self, jobject document, jlong journal)
{
	pdf_document *doc = pointer_in(env, document);
	fz_context *ctx;

	if (!doc || !(ctx = begin_call(env)))
		return;
	pdf_drop_journal(ctx, doc->journal);
	doc->journal = (pdf_journal *)(intptr_t)journal;
	end_call(env, ctx, 0);
}
