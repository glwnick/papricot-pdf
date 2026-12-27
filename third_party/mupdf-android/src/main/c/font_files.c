// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// The functions of NativeFonts in :core:engine-mupdf: reads a font file the reader picked (docs/adr/0078-fonts-for-added-text.md).
//
// Such a file comes from anywhere, so the app never uses it as it is. HarfBuzz checks every table it knows and writes the
// font anew without the rest: without the programs that fit letters to pixels, which are code, without pictures and tables
// nobody asked for, in one weight if it has many, and as one font if the file holds several.

#include "own_calls.h"

#include <hb-ot.h>
#include <hb-subset.h>

#define FN(NAME) Java_eu_gn33_papricot_core_engine_mupdf_NativeFonts_##NAME

#define BOLD 1
#define ITALIC 2
#define NOT_TO_BE_EMBEDDED 4

// Where the table OS/2 has a font's weight (usWeightClass), what its maker allows (fsType) and its look (fsSelection).
#define WEIGHT_OFFSET 4
#define RIGHTS_OFFSET 8
#define LOOK_OFFSET 62
#define SEMI_BOLD 600
#define RESTRICTED 0x0002
#define USAGE 0x000F
#define ONLY_BITMAPS 0x0200
#define LOOKS_ITALIC 0x0001
#define LOOKS_OBLIQUE 0x0200

static const hb_tag_t tables_left_out[] = {
	// Letters in color, which are pictures.
	HB_TAG('C', 'B', 'D', 'T'), HB_TAG('C', 'B', 'L', 'C'), HB_TAG('s', 'b', 'i', 'x'), HB_TAG('S', 'V', 'G', ' '),
	HB_TAG('C', 'O', 'L', 'R'), HB_TAG('C', 'P', 'A', 'L'), HB_TAG('E', 'B', 'D', 'T'), HB_TAG('E', 'B', 'L', 'C'),
	HB_TAG('E', 'B', 'S', 'C'), HB_TAG('b', 'd', 'a', 't'), HB_TAG('b', 'l', 'o', 'c'),
	// What only other systems use, or proves who made the file.
	HB_TAG('D', 'S', 'I', 'G'), HB_TAG('m', 'e', 't', 'a'), HB_TAG('S', 'T', 'A', 'T'), HB_TAG('M', 'A', 'T', 'H'),
	HB_TAG('h', 'd', 'm', 'x'), HB_TAG('L', 'T', 'S', 'H'), HB_TAG('V', 'D', 'M', 'X'), HB_TAG('P', 'C', 'L', 'T'),
};

static int has_table(hb_face_t *face, hb_tag_t tag)
{
	hb_blob_t *table = hb_face_reference_table(face, tag);
	int len = hb_blob_get_length(table);

	hb_blob_destroy(table);
	return len > 0;
}

// Its letters must be in one of the two formats PDF knows.
//
// As cut_face in text_fonts.c: between fz_hb_lock and fz_hb_unlock, where nothing may throw.
static hb_blob_t *clean_font(const fz_buffer *font)
{
	hb_blob_t *blob = hb_blob_create_or_fail((const char *)font->data, font->len, HB_MEMORY_MODE_READONLY, NULL, NULL);
	hb_face_t *face = blob != NULL ? hb_face_create_or_fail(blob, 0) : NULL;
	hb_subset_input_t *input = face != NULL && hb_face_get_glyph_count(face) > 0 ? hb_subset_input_create_or_fail() : NULL;
	hb_face_t *clean = NULL;
	hb_blob_t *written = NULL;

	if (input != NULL)
	{
		hb_set_t *left_out;
		size_t i;

		hb_subset_input_keep_everything(input);
		hb_subset_input_set_flags(input, HB_SUBSET_FLAGS_NO_HINTING | HB_SUBSET_FLAGS_RETAIN_GIDS |
			HB_SUBSET_FLAGS_NOTDEF_OUTLINE | HB_SUBSET_FLAGS_NO_PRUNE_UNICODE_RANGES | HB_SUBSET_FLAGS_DOWNGRADE_CFF2);
		left_out = hb_subset_input_set(input, HB_SUBSET_SETS_DROP_TABLE_TAG);
		for (i = 0; i < sizeof tables_left_out / sizeof *tables_left_out; i++)
			hb_set_add(left_out, tables_left_out[i]);
		if (!hb_ot_var_has_data(face) || hb_subset_input_pin_all_axes_to_default(input, face))
			clean = hb_subset_or_fail(face, input);
	}
	if (clean != NULL && (has_table(clean, HB_TAG('g', 'l', 'y', 'f')) || has_table(clean, HB_TAG('C', 'F', 'F', ' '))))
		written = hb_face_reference_blob(clean);
	hb_face_destroy(clean);
	hb_subset_input_destroy(input);
	hb_face_destroy(face);
	hb_blob_destroy(blob);
	return written;
}

// Draws every letter once: whatever is wrong with one is found here, not when the font is used.
static int has_letters(fz_context *ctx, fz_font *font)
{
	int gid, drawn = 0;

	for (gid = 0; gid < font->glyph_count; gid++)
	{
		fz_path *path = fz_outline_glyph(ctx, font, gid, fz_identity);
		drawn |= path != NULL && fz_bound_path(ctx, path, NULL, fz_identity).x1 > 0;
		fz_drop_path(ctx, path);
	}
	return drawn;
}

// Writes the font in from, cleaned, into into. Returns 0 if it is none that can be used.
JNIEXPORT jboolean JNICALL FN(clean)(JNIEnv *env, jobject self, jobject from, jobject into)
{
	fz_buffer *font = pointer_in(env, from);
	fz_buffer *out = pointer_in(env, into);
	hb_blob_t *blob = NULL;
	fz_font *made = NULL;
	fz_context *ctx;
	int usable = 0, failed = 0;

	if (!font || !out || !(ctx = begin_call(env)))
		return 0;
	fz_var(blob);
	fz_var(made);
	fz_var(usable);
	fz_hb_lock(ctx);
	fz_try(ctx)
	{
		unsigned int len = 0;
		const char *data;

		blob = clean_font(font);
		data = blob != NULL ? hb_blob_get_data(blob, &len) : NULL;
		if (len > 0)
			fz_append_data(ctx, out, data, len);
	}
	fz_always(ctx)
	{
		hb_blob_destroy(blob);
		fz_hb_unlock(ctx);
	}
	fz_catch(ctx)
		failed = 1;

	if (!failed && out->len > 0)
	{
		fz_try(ctx)
		{
			made = fz_new_font_from_buffer(ctx, NULL, out, 0, 0);
			usable = has_letters(ctx, made);
		}
		fz_always(ctx)
			fz_drop_font(ctx, made);
		fz_catch(ctx)
		{
			// Something is wrong with the font, unless memory or the system is what failed.
			if (fz_caught(ctx) == FZ_ERROR_SYSTEM)
				failed = 1;
			else
				fz_ignore_error(ctx);
			usable = 0;
		}
	}
	end_call(env, ctx, failed);
	return usable && !failed;
}

static jstring name_of(JNIEnv *env, hb_face_t *face, hb_ot_name_id_t preferred, hb_ot_name_id_t common)
{
	uint16_t text[128];
	unsigned int len = sizeof text / sizeof *text;

	if (hb_ot_name_get_utf16(face, preferred, HB_LANGUAGE_INVALID, &len, text) == 0)
	{
		len = sizeof text / sizeof *text;
		hb_ot_name_get_utf16(face, common, HB_LANGUAGE_INVALID, &len, text);
	}
	return (*env)->NewString(env, text, len);
}

// The names of the family and the style of a cleaned font, or of any font at all.
JNIEXPORT jobjectArray JNICALL FN(names)(JNIEnv *env, jobject self, jobject from)
{
	fz_buffer *font = pointer_in(env, from);
	jobjectArray names = NULL;
	jstring family, style;
	hb_blob_t *blob;
	hb_face_t *face;
	fz_context *ctx;

	if (!font || !(ctx = begin_call(env)))
		return NULL;
	fz_hb_lock(ctx);
	blob = hb_blob_create((const char *)font->data, font->len, HB_MEMORY_MODE_READONLY, NULL, NULL);
	face = hb_face_create(blob, 0);
	family = name_of(env, face, HB_OT_NAME_ID_TYPOGRAPHIC_FAMILY, HB_OT_NAME_ID_FONT_FAMILY);
	style = name_of(env, face, HB_OT_NAME_ID_TYPOGRAPHIC_SUBFAMILY, HB_OT_NAME_ID_FONT_SUBFAMILY);
	hb_face_destroy(face);
	hb_blob_destroy(blob);
	fz_hb_unlock(ctx);
	if (family && style)
		names = (*env)->NewObjectArray(env, 2, (*env)->FindClass(env, "java/lang/String"), family);
	if (names)
		(*env)->SetObjectArrayElement(env, names, 1, style);
	end_call(env, ctx, 0);
	return names;
}

static int two_bytes(const char *data, unsigned int len, unsigned int at)
{
	return at + 2 <= len ? (unsigned char)data[at] << 8 | (unsigned char)data[at + 1] : 0;
}

// How the letters look, and whether the font's maker lets nobody put it into a document.
JNIEXPORT jint JNICALL FN(traits)(JNIEnv *env, jobject self, jobject from)
{
	fz_buffer *font = pointer_in(env, from);
	hb_blob_t *blob, *table;
	hb_face_t *face;
	fz_context *ctx;
	const char *data;
	unsigned int len;
	int rights, traits = 0;

	if (!font || !(ctx = begin_call(env)))
		return 0;
	fz_hb_lock(ctx);
	blob = hb_blob_create((const char *)font->data, font->len, HB_MEMORY_MODE_READONLY, NULL, NULL);
	face = hb_face_create(blob, 0);
	table = hb_face_reference_table(face, HB_TAG('O', 'S', '/', '2'));
	data = hb_blob_get_data(table, &len);
	if (two_bytes(data, len, WEIGHT_OFFSET) >= SEMI_BOLD)
		traits |= BOLD;
	if (two_bytes(data, len, LOOK_OFFSET) & (LOOKS_ITALIC | LOOKS_OBLIQUE))
		traits |= ITALIC;
	rights = two_bytes(data, len, RIGHTS_OFFSET);
	// The least strict of several usages counts, as the format says.
	if ((rights & USAGE) == RESTRICTED || (rights & ONLY_BITMAPS))
		traits |= NOT_TO_BE_EMBEDDED;
	hb_blob_destroy(table);
	hb_face_destroy(face);
	hb_blob_destroy(blob);
	fz_hb_unlock(ctx);
	end_call(env, ctx, 0);
	return traits;
}
