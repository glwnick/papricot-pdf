// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// The functions of NativeRedaction in :core:engine-mupdf (docs/adr/0080-redaction.md). They work on a document of the
// binding's, under the same lock as its own calls on it.

#include "compressing.h"
#include "own_calls.h"
#include "redacting.h"

#define FN(NAME) Java_eu_gn33_papricot_core_engine_mupdf_NativeRedaction_##NAME

// The numbers of a mark: two for each corner.
#define NUMBERS 8

typedef struct
{
	area *areas;
	int *colors;
	int count;
} mark_list;

static void drop_marks(fz_context *ctx, mark_list *marks)
{
	fz_free(ctx, marks->areas);
	fz_free(ctx, marks->colors);
}

// Reads the marks; one with nothing inside is left out. There is a color for each, or colors is NULL.
static mark_list read_marks(fz_context *ctx, JNIEnv *env, jfloatArray corners, jintArray colors)
{
	mark_list marks = { NULL, NULL, 0 };
	int i, j, count = (*env)->GetArrayLength(env, corners) / NUMBERS;

	fz_var(marks);
	fz_try(ctx)
	{
		marks.areas = fz_malloc_array(ctx, count + 1, area);
		marks.colors = fz_calloc(ctx, count + 1, sizeof *marks.colors);
		for (i = 0; i < count; i++)
		{
			jfloat numbers[NUMBERS];
			fz_point points[4];
			(*env)->GetFloatArrayRegion(env, corners, i * NUMBERS, NUMBERS, numbers);
			for (j = 0; j < 4; j++)
				points[j] = fz_make_point(numbers[2 * j], numbers[2 * j + 1]);
			if (!make_area(&marks.areas[marks.count], points))
				continue;
			if (colors)
				(*env)->GetIntArrayRegion(env, colors, i, 1, &marks.colors[marks.count]);
			marks.count++;
		}
	}
	fz_catch(ctx)
	{
		drop_marks(ctx, &marks);
		fz_rethrow(ctx);
	}
	return marks;
}

JNIEXPORT jlong JNICALL FN(newRedaction)(JNIEnv *env, jobject self, jobject document)
{
	pdf_document *doc = pointer_in(env, document);
	redaction *work = NULL;
	fz_context *ctx;
	int failed = 0;

	if (!doc || !(ctx = begin_call(env)))
		return 0;
	fz_try(ctx)
		work = new_redaction(ctx, doc);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
	return (jlong)(intptr_t)work;
}

JNIEXPORT void JNICALL FN(dropRedaction)(JNIEnv *env, jobject self, jlong work)
{
	fz_context *ctx = begin_call(env);

	if (!ctx)
		return;
	drop_redaction(ctx, (redaction *)(intptr_t)work);
	end_call(env, ctx, 0);
}

JNIEXPORT void JNICALL FN(redactPage)(JNIEnv *env, jobject self, jlong work, jobject page, jfloatArray corners, jintArray colors)
{
	pdf_page *in = pointer_in(env, page);
	mark_list marks = { NULL, NULL, 0 };
	fz_context *ctx;
	int failed = 0;

	if (!in || !(ctx = begin_call(env)))
		return;
	fz_var(marks);
	fz_try(ctx)
	{
		marks = read_marks(ctx, env, corners, colors);
		redact_page(ctx, (redaction *)(intptr_t)work, in, marks.areas, marks.colors, marks.count);
	}
	fz_always(ctx)
		drop_marks(ctx, &marks);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
}

JNIEXPORT jboolean JNICALL FN(isMarked)(JNIEnv *env, jobject self, jlong work, jobject page, jobject annotation, jfloatArray corners)
{
	pdf_page *in = pointer_in(env, page);
	pdf_obj *object = pointer_in(env, annotation);
	mark_list marks = { NULL, NULL, 0 };
	fz_context *ctx;
	int marked = 0, failed = 0;

	if (!in || !object || !(ctx = begin_call(env)))
		return JNI_FALSE;
	fz_var(marks);
	fz_var(marked);
	fz_try(ctx)
	{
		marks = read_marks(ctx, env, corners, NULL);
		marked = is_annotation_marked(ctx, (redaction *)(intptr_t)work, in, object, marks.areas, marks.count);
	}
	fz_always(ctx)
		drop_marks(ctx, &marks);
	fz_catch(ctx)
		failed = 1;
	end_call(env, ctx, failed);
	return marked ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL FN(replaced)(JNIEnv *env, jobject self, jlong handle)
{
	redaction *work = (redaction *)(intptr_t)handle;
	int i, count = replaced_count(work);
	jintArray numbers = (*env)->NewIntArray(env, count);

	for (i = 0; numbers && i < count; i++)
	{
		jint number = replaced_number(work, i);
		(*env)->SetIntArrayRegion(env, numbers, i, 1, &number);
	}
	return numbers;
}

JNIEXPORT jintArray JNICALL FN(drawnFonts)(JNIEnv *env, jobject self, jlong handle)
{
	redaction *work = (redaction *)(intptr_t)handle;
	int i, count = drawn_font_count(work);
	jintArray numbers = (*env)->NewIntArray(env, count);

	for (i = 0; numbers && i < count; i++)
	{
		jint number = drawn_font_number(work, i);
		(*env)->SetIntArrayRegion(env, numbers, i, 1, &number);
	}
	return numbers;
}

static jbyteArray letters_of(JNIEnv *env, const unsigned char *letters)
{
	jbyteArray bytes = (*env)->NewByteArray(env, LETTER_BYTES);

	if (bytes && letters)
		(*env)->SetByteArrayRegion(env, bytes, 0, LETTER_BYTES, (const jbyte *)letters);
	return bytes;
}

JNIEXPORT jbyteArray JNICALL FN(lostLetters)(JNIEnv *env, jobject self, jlong handle, jint at)
{
	return letters_of(env, lost_letters((redaction *)(intptr_t)handle, at));
}

JNIEXPORT jbyteArray JNICALL FN(drawnLetters)(JNIEnv *env, jobject self, jlong walk, jint font)
{
	fz_context *ctx = begin_call(env);
	jbyteArray bytes;

	if (!ctx)
		return NULL;
	bytes = letters_of(env, drawn_letters(ctx, (content_walk *)(intptr_t)walk, font));
	end_call(env, ctx, 0);
	return bytes;
}

JNIEXPORT jboolean JNICALL FN(isDrawn)(JNIEnv *env, jobject self, jlong walk, jint number)
{
	fz_context *ctx = begin_call(env);
	int drawn;

	if (!ctx)
		return JNI_TRUE;
	drawn = is_drawn(ctx, (content_walk *)(intptr_t)walk, number);
	end_call(env, ctx, 0);
	return drawn ? JNI_TRUE : JNI_FALSE;
}
