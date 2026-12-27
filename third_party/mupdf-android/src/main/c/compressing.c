// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// The functions of NativeCompression in :core:engine-mupdf (docs/adr/0076-compressing.md). They work on a document of the
// binding's, under the same lock as its own calls on it.

#include "compressing.h"
#include "own_calls.h"

#define FN(NAME) Java_eu_gn33_papricot_core_engine_mupdf_NativeCompression_##NAME

static pdf_document *document_of(JNIEnv *env, jobject document)
{
	return (pdf_document *)pointer_in(env, document);
}

JNIEXPORT jlong JNICALL FN(newWalk)(JNIEnv *env, jobject self, jobject document)
{
	pdf_document *doc = document_of(env, document);
	content_walk *walk = NULL;
	fz_context *ctx;
	int failed = 0;

	if (!doc || !(ctx = begin_call(env)))
		return 0;
	fz_try(ctx)
		walk = new_content_walk(ctx, doc);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
	return (jlong)(intptr_t)walk;
}

JNIEXPORT void JNICALL FN(dropWalk)(JNIEnv *env, jobject self, jlong walk)
{
	fz_context *ctx = begin_call(env);

	if (!ctx)
		return;
	drop_content_walk(ctx, (content_walk *)(intptr_t)walk);
	end_call(env, ctx, 0);
}

JNIEXPORT void JNICALL FN(walkPage)(JNIEnv *env, jobject self, jlong walk, jint page)
{
	fz_context *ctx = begin_call(env);
	int failed = 0;

	if (!ctx)
		return;
	fz_try(ctx)
		walk_page(ctx, (content_walk *)(intptr_t)walk, page);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
}

JNIEXPORT void JNICALL FN(walkObject)(JNIEnv *env, jobject self, jlong walk, jint number)
{
	fz_context *ctx = begin_call(env);
	int failed = 0;

	if (!ctx)
		return;
	fz_try(ctx)
		walk_object(ctx, (content_walk *)(intptr_t)walk, number);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
}

JNIEXPORT jint JNICALL FN(cutFonts)(JNIEnv *env, jobject self, jlong walk)
{
	fz_context *ctx = begin_call(env);
	int count = 0, failed = 0;

	if (!ctx)
		return 0;
	fz_var(count);
	fz_try(ctx)
		count = cut_fonts(ctx, (content_walk *)(intptr_t)walk);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
	return count;
}

typedef struct
{
	JNIEnv *env;
	jfloatArray sizes;
	jintArray numbers;
	int at;
} size_list;

static void add_size(fz_context *ctx, void *arg, int num, float width, float height)
{
	size_list *list = arg;
	jfloat size[] = { width, height };
	jint number = num;

	(*list->env)->SetIntArrayRegion(list->env, list->numbers, list->at, 1, &number);
	(*list->env)->SetFloatArrayRegion(list->env, list->sizes, 2 * list->at, 2, size);
	list->at++;
}

JNIEXPORT jint JNICALL FN(countPictures)(JNIEnv *env, jobject self, jlong walk)
{
	fz_context *ctx = begin_call(env);
	int count;

	if (!ctx)
		return 0;
	count = count_pictures(ctx, (content_walk *)(intptr_t)walk);
	end_call(env, ctx, 0);
	return count;
}

JNIEXPORT void JNICALL FN(pictureSizes)(JNIEnv *env, jobject self, jlong walk, jintArray numbers, jfloatArray sizes)
{
	fz_context *ctx = begin_call(env);
	size_list list = { env, sizes, numbers, 0 };

	if (!ctx)
		return;
	picture_sizes(ctx, (content_walk *)(intptr_t)walk, add_size, &list);
	end_call(env, ctx, 0);
}

static jlong encode(JNIEnv *env, jobject document, int number, int width, int height, int quality, int replace)
{
	pdf_document *doc = document_of(env, document);
	fz_context *ctx;
	size_t len = 0;
	int failed = 0;

	if (!doc || !(ctx = begin_call(env)))
		return 0;
	fz_var(len);
	fz_try(ctx)
		len = encode_picture(ctx, doc, number, width, height, quality, replace);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
	return (jlong)len;
}

JNIEXPORT jlong JNICALL FN(encodePicture)(JNIEnv *env, jobject self, jobject document, jint number, jint width, jint height, jint quality)
{
	return encode(env, document, number, width, height, quality, 1);
}

JNIEXPORT jlong JNICALL FN(measurePicture)(JNIEnv *env, jobject self, jobject document, jint number, jint width, jint height, jint quality)
{
	return encode(env, document, number, width, height, quality, 0);
}
