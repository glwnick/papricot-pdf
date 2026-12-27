// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// The functions of NativeLetters in :core:engine-mupdf: the letters of a page's structured text and where they are, all at
// once. MuPDF's binding gives them one by one, each with four new objects, which took 40 ms for a page of text; this takes
// less than one (docs/adr/0082-tool-performance.md).

#include "own_calls.h"

#define FN(NAME) Java_eu_gn33_papricot_core_engine_mupdf_NativeLetters_##NAME

// What stands for the start of a line in the codes, less its writing mode: no code point is below 0.
#define LINE -1

// How many numbers the place of a letter has, and the direction of a line.
#define PLACE 8
#define DIRECTION 2

typedef struct
{
	int letters;
	int lines;
	int most;

	// Where the next goes, or NULL while they are counted.
	jint *codes;
	jfloat *places;
} letter_list;

static void add_line(letter_list *list, const fz_stext_line *line)
{
	const fz_stext_char *letter;

	list->lines++;
	if (list->codes)
	{
		*list->codes++ = LINE - line->wmode;
		*list->places++ = line->dir.x;
		*list->places++ = line->dir.y;
	}
	for (letter = line->first_char; letter && list->letters < list->most; letter = letter->next)
	{
		list->letters++;
		if (list->codes)
		{
			const fz_quad at = letter->quad;
			const jfloat numbers[PLACE] = { at.ul.x, at.ul.y, at.ur.x, at.ur.y, at.ll.x, at.ll.y, at.lr.x, at.lr.y };

			// A letter that stands for nothing known is never taken for a line.
			*list->codes++ = letter->c < 0 ? FZ_REPLACEMENT_CHARACTER : letter->c;
			memcpy(list->places, numbers, sizeof(numbers));
			list->places += PLACE;
		}
	}
}

// In the order of the page: an element of its structure where it stands, with what is in it.
static void add_blocks(letter_list *list, const fz_stext_block *block)
{
	for (; block && list->letters < list->most; block = block->next)
	{
		if (block->type == FZ_STEXT_BLOCK_TEXT)
		{
			const fz_stext_line *line;

			for (line = block->u.t.first_line; line && list->letters < list->most; line = line->next)
				add_line(list, line);
		}
		else if (block->type == FZ_STEXT_BLOCK_STRUCT && block->u.s.down)
			add_blocks(list, block->u.s.down->first_block);
	}
}

// Returns codes and places, each an array: for each line its start and direction, and for each of its letters, of which there
// are at most most, the code point and the four corners.
JNIEXPORT jobjectArray JNICALL FN(read)(JNIEnv *env, jobject self, jobject text, jint most)
{
	const fz_stext_page *page = pointer_in(env, text);
	letter_list list = { 0, 0, most, NULL, NULL };
	jclass type = (*env)->FindClass(env, "java/lang/Object");
	jobjectArray both = type ? (*env)->NewObjectArray(env, 2, type, NULL) : NULL;
	jintArray codes;
	jfloatArray places;
	jint *all_codes = NULL;
	jfloat *all_places = NULL;

	if (!page || !both)
		return both;
	add_blocks(&list, page->first_block);
	codes = (*env)->NewIntArray(env, list.lines + list.letters);
	places = codes ? (*env)->NewFloatArray(env, list.lines * DIRECTION + list.letters * PLACE) : NULL;
	if (!places)
		return NULL;
	all_codes = (*env)->GetIntArrayElements(env, codes, NULL);
	all_places = all_codes ? (*env)->GetFloatArrayElements(env, places, NULL) : NULL;
	if (all_places)
	{
		list = (letter_list){ 0, 0, most, all_codes, all_places };
		add_blocks(&list, page->first_block);
		(*env)->ReleaseFloatArrayElements(env, places, all_places, 0);
	}
	if (all_codes)
		(*env)->ReleaseIntArrayElements(env, codes, all_codes, 0);
	if (!all_places)
		return NULL;
	(*env)->SetObjectArrayElement(env, both, 0, codes);
	(*env)->SetObjectArrayElement(env, both, 1, places);
	return both;
}
