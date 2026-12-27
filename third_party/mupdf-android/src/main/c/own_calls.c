// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// What the app's own functions called from Java have in common (such as compressing.c and font_files.c), the only ones it has besides
// MuPDF's binding.
//
// MuPDF needs a context on each thread, and the binding keeps its own to itself. So the first one it makes is remembered
// (--wrap in build.gradle.kts), and each call here works with a copy, which shares its memory limit, store and locks.

#include "own_calls.h"

#include <stdint.h>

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

fz_context *begin_call(JNIEnv *env)
{
	fz_context *ctx = first_context ? fz_clone_context(first_context) : NULL;

	if (!ctx)
		throw(env, "no context");
	return ctx;
}

void end_call(JNIEnv *env, fz_context *ctx, int failed)
{
	if (failed)
		throw(env, fz_convert_error(ctx, NULL));
	fz_drop_context(ctx);
}

void *pointer_in(JNIEnv *env, jobject object)
{
	jclass type = (*env)->GetObjectClass(env, object);
	jfieldID pointer = (*env)->GetFieldID(env, type, "pointer", "J");

	return pointer ? (void *)(intptr_t)(*env)->GetLongField(env, object, pointer) : NULL;
}
