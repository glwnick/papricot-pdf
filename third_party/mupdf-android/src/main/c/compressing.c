// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// The functions of NativeCompression in :core:engine-mupdf (docs/adr/0076-compressing.md), the only ones the app has besides
// MuPDF's binding. They work on a document of the binding's, under the same lock as its own calls on it.
//
// MuPDF needs a context on each thread, and the binding keeps its own to itself. So the first one it makes is remembered
// (--wrap in build.gradle.kts), and each call here works with a copy, which shares its memory limit, store and locks.

#include "compressing.h"

#include <jni.h>
#include <limits.h>

#define FN(NAME) Java_eu_gn33_papricot_core_engine_mupdf_NativeCompression_##NAME

// The names --wrap gives the function and its replacement.
fz_context *__real_fz_new_context_imp(const fz_alloc_context *alloc, const fz_locks_context *locks, size_t max_store, const char *version);
fz_context *__wrap_fz_new_context_imp(const fz_alloc_context *alloc, const fz_locks_context *locks, size_t max_store, const char *version);

static fz_context *first_context;

fz_context *__wrap_fz_new_context_imp(const fz_alloc_context *alloc, const fz_locks_context *locks, size_t max_store, const char *version)
{
	fz_context *ctx = __real_fz_new_context_imp(alloc, locks, max_store, version);

	if (!first_context)
		first_context = ctx;
	return ctx;
}

static void throw(JNIEnv *env, const char *message)
{
	jclass type = (*env)->FindClass(env, "java/lang/RuntimeException");

	if (type)
		(*env)->ThrowNew(env, type, message);
}

static fz_context *begin(JNIEnv *env)
{
	fz_context *ctx = first_context ? fz_clone_context(first_context) : NULL;

	if (!ctx)
		throw(env, "no context");
	return ctx;
}

// Ends a call; failed says whether MuPDF's error is still to be thrown.
static void end(JNIEnv *env, fz_context *ctx, int failed)
{
	if (failed)
	{
		throw(env, fz_convert_error(ctx, NULL));
	}
	fz_drop_context(ctx);
}

static pdf_document *document_of(JNIEnv *env, jobject document)
{
	jclass type = (*env)->GetObjectClass(env, document);
	jfieldID pointer = (*env)->GetFieldID(env, type, "pointer", "J");

	return pointer ? (pdf_document *)(intptr_t)(*env)->GetLongField(env, document, pointer) : NULL;
}

JNIEXPORT jlong JNICALL FN(newWalk)(JNIEnv *env, jobject self, jobject document)
{
	pdf_document *doc = document_of(env, document);
	content_walk *walk = NULL;
	fz_context *ctx;
	int failed = 0;

	if (!doc || !(ctx = begin(env)))
		return 0;
	fz_try(ctx)
		walk = new_content_walk(ctx, doc);
	fz_catch(ctx)
		failed = 1;
	end(env, ctx, failed);
	return (jlong)(intptr_t)walk;
}

JNIEXPORT void JNICALL FN(dropWalk)(JNIEnv *env, jobject self, jlong walk)
{
	fz_context *ctx = begin(env);

	if (!ctx)
		return;
	drop_content_walk(ctx, (content_walk *)(intptr_t)walk);
	end(env, ctx, 0);
}

JNIEXPORT void JNICALL FN(walkPage)(JNIEnv *env, jobject self, jlong walk, jint page)
{
	fz_context *ctx = begin(env);
	int failed = 0;

	if (!ctx)
		return;
	fz_try(ctx)
		walk_page(ctx, (content_walk *)(intptr_t)walk, page);
	fz_catch(ctx)
		failed = 1;
	end(env, ctx, failed);
}

JNIEXPORT void JNICALL FN(walkObject)(JNIEnv *env, jobject self, jlong walk, jint number)
{
	fz_context *ctx = begin(env);
	int failed = 0;

	if (!ctx)
		return;
	fz_try(ctx)
		walk_object(ctx, (content_walk *)(intptr_t)walk, number);
	fz_catch(ctx)
		failed = 1;
	end(env, ctx, failed);
}

JNIEXPORT jint JNICALL FN(cutFonts)(JNIEnv *env, jobject self, jlong walk)
{
	fz_context *ctx = begin(env);
	int count = 0, failed = 0;

	if (!ctx)
		return 0;
	fz_var(count);
	fz_try(ctx)
		count = cut_fonts(ctx, (content_walk *)(intptr_t)walk);
	fz_catch(ctx)
		failed = 1;
	end(env, ctx, failed);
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
	fz_context *ctx = begin(env);
	int count;

	if (!ctx)
		return 0;
	count = count_pictures(ctx, (content_walk *)(intptr_t)walk);
	end(env, ctx, 0);
	return count;
}

JNIEXPORT void JNICALL FN(pictureSizes)(JNIEnv *env, jobject self, jlong walk, jintArray numbers, jfloatArray sizes)
{
	fz_context *ctx = begin(env);
	size_list list = { env, sizes, numbers, 0 };

	if (!ctx)
		return;
	picture_sizes(ctx, (content_walk *)(intptr_t)walk, add_size, &list);
	end(env, ctx, 0);
}

static jlong encode(JNIEnv *env, jobject document, int number, int width, int height, int quality, int replace)
{
	pdf_document *doc = document_of(env, document);
	fz_context *ctx;
	size_t len = 0;
	int failed = 0;

	if (!doc || !(ctx = begin(env)))
		return 0;
	fz_var(len);
	fz_try(ctx)
		len = encode_picture(ctx, doc, number, width, height, quality, replace);
	fz_catch(ctx)
		failed = 1;
	end(env, ctx, failed);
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
