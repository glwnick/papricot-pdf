// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

#ifndef PAPRICOT_OWN_CALLS_H
#define PAPRICOT_OWN_CALLS_H

#include "mupdf/fitz.h"

#include <jni.h>

// A context for a call of the app's own from Java, which end_call ends; or NULL, with an exception thrown.
fz_context *begin_call(JNIEnv *env);

// Ends a call; failed says whether MuPDF's error is still to be thrown.
void end_call(JNIEnv *env, fz_context *ctx, int failed);

// What an object of MuPDF's binding stands for, or NULL if it was let go.
void *pointer_in(JNIEnv *env, jobject object);

#endif
