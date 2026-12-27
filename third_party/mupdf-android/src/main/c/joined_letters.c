// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Puts right what MuPDF gets wrong about the letters of a page it reads.
//
// Letters that are drawn as one keep their order where a line runs right to left (docs/adr/0078-fonts-for-added-text.md).
// Most files draw such a line from left to right, so MuPDF turns its characters round to read it. The letters of a joined
// glyph were in the order they are read in already: turned round with the rest, every Arabic word with a joined lam and alef
// was misspelt, and no search found it. They are put back here, once MuPDF has read the page.
//
// Vertical lines are put together again (docs/adr/0023-text-selection.md). MuPDF takes the advance of most vertical fonts the
// wrong way round, so it puts each character where the next one is, finds the next one far from there, and makes a line of
// every one: no search found a word of more than one character.

#include "mupdf/fitz.h"
#include "mupdf/ucdn.h"

#include <math.h>

// The page being read on this thread, by what, and what MuPDF does at its end.
static _Thread_local const fz_device *reader;
static _Thread_local fz_stext_page *read_page;
static _Thread_local void (*close_reader)(fz_context *ctx, fz_device *dev);

// The names --wrap gives the function and its replacement.
fz_device *__real_fz_new_stext_device(fz_context *ctx, fz_stext_page *page, const fz_stext_options *options);
fz_device *__wrap_fz_new_stext_device(fz_context *ctx, fz_stext_page *page, const fz_stext_options *options);

// MuPDF gives only the first letter of a glyph its width, and puts the others where the glyph ends.
static int has_width(const fz_stext_char *ch)
{
	return hypotf(ch->quad.lr.x - ch->quad.ll.x, ch->quad.lr.y - ch->quad.ll.y) > 0.001f;
}

// Marks above and below letters have no width either, and belong to no glyph but their own.
static int is_later_letter(const fz_stext_char *ch)
{
	int category = ucdn_get_general_category(ch->c);

	return (ch->bidi & 1) && !has_width(ch) && category != UCDN_GENERAL_CATEGORY_MN && category != UCDN_GENERAL_CATEGORY_ME;
}

static int is_of_glyph(const fz_stext_char *a, const fz_stext_char *b)
{
	return (b->bidi & 1) && a->font == b->font && a->quad.ll.x == b->quad.lr.x && a->quad.ll.y == b->quad.lr.y;
}

// The first letter of the glyph whose last one is ch, if they stand the wrong way round; otherwise NULL.
static fz_stext_char *turned_first(fz_stext_char *ch)
{
	fz_stext_char *next;

	if (!is_later_letter(ch))
		return NULL;
	for (next = ch->next; next != NULL && is_of_glyph(ch, next); next = next->next)
		if (has_width(next))
			return next;
	return NULL;
}

static void put_line_right(fz_stext_line *line)
{
	fz_stext_char **link = &line->first_char;

	while (*link != NULL)
	{
		fz_stext_char *ch = *link;
		fz_stext_char *first = turned_first(ch);

		if (first != NULL)
		{
			// From ch to first, each goes before the one ahead of it.
			fz_stext_char *after = first->next;
			fz_stext_char *turned = after;
			fz_stext_char *at = ch;

			while (at != after)
			{
				fz_stext_char *next = at->next;
				at->next = turned;
				turned = at;
				at = next;
			}
			*link = first;
			if (after == NULL)
				line->last_char = ch;
		}
		link = &ch->next;
	}
}

static int was_turned(const fz_stext_line *line)
{
	const fz_stext_char *ch;

	for (ch = line->first_char; ch != NULL; ch = ch->next)
		if (ch->bidi == 3)
			return 1;
	return 0;
}

// Between the characters of a vertical line, as a share of their size.
#define MAX_VERTICAL_GAP 0.5f

static fz_point mirrored(fz_point start, fz_point end)
{
	return fz_make_point(2 * end.x - start.x, 2 * end.y - start.y);
}

// MuPDF's place of a character whose advance it took the wrong way round begins where the next one does.
static void put_characters_right(fz_stext_line *line)
{
	fz_stext_char *ch;

	line->bbox = fz_empty_rect;
	for (ch = line->first_char; ch != NULL; ch = ch->next)
	{
		float x = ch->quad.ur.x - ch->quad.ul.x;
		float y = ch->quad.ur.y - ch->quad.ul.y;

		if (x * line->dir.x + y * line->dir.y < 0)
		{
			ch->quad.ul = mirrored(ch->quad.ul, ch->quad.ur);
			ch->quad.ll = mirrored(ch->quad.ll, ch->quad.lr);
			ch->origin.x += 2 * x;
			ch->origin.y += 2 * y;
		}
		line->bbox = fz_union_rect(line->bbox, fz_rect_from_quad(ch->quad));
	}
}

static int goes_on(const fz_stext_line *line, const fz_stext_line *next)
{
	const fz_stext_char *last = line->last_char;
	const fz_stext_char *first = next->first_char;

	return next->wmode == 1 && last != NULL && first != NULL &&
		line->dir.x * next->dir.x + line->dir.y * next->dir.y > 0.999f &&
		hypotf(first->quad.ul.x - last->quad.ur.x, first->quad.ul.y - last->quad.ur.y) < first->size * MAX_VERTICAL_GAP;
}

static void put_vertical_lines_right(fz_stext_block *block)
{
	fz_stext_line *line;

	for (line = block->u.t.first_line; line != NULL; line = line->next)
		if (line->wmode == 1)
			put_characters_right(line);
	for (line = block->u.t.first_line; line != NULL; line = line->next)
	{
		// The lines taken in lie in the page's own memory, which goes with the page.
		while (line->wmode == 1 && line->next != NULL && goes_on(line, line->next))
		{
			fz_stext_line *next = line->next;

			line->last_char->next = next->first_char;
			line->last_char = next->last_char;
			line->flags = next->flags;
			line->bbox = fz_union_rect(line->bbox, next->bbox);
			line->next = next->next;
			if (next->next != NULL)
				next->next->prev = line;
			else
				block->u.t.last_line = line;
		}
	}
}

static int is_vertical(const fz_stext_block *block)
{
	const fz_stext_line *line;

	for (line = block->u.t.first_line; line != NULL; line = line->next)
		if (line->wmode == 1)
			return 1;
	return 0;
}

static void put_right(fz_stext_block *block)
{
	fz_stext_line *line;

	for (; block != NULL; block = block->next)
	{
		if (block->type == FZ_STEXT_BLOCK_STRUCT && block->u.s.down != NULL)
			put_right(block->u.s.down->first_block);
		if (block->type != FZ_STEXT_BLOCK_TEXT)
			continue;
		if (is_vertical(block))
		{
			put_vertical_lines_right(block);
			block->bbox = fz_empty_rect;
			for (line = block->u.t.first_line; line != NULL; line = line->next)
				block->bbox = fz_union_rect(block->bbox, line->bbox);
		}
		for (line = block->u.t.first_line; line != NULL; line = line->next)
			if (was_turned(line))
				put_line_right(line);
	}
}

static void close_and_put_right(fz_context *ctx, fz_device *dev)
{
	close_reader(ctx, dev);
	if (dev == reader)
		put_right(read_page->first_block);
	reader = NULL;
}

fz_device *__wrap_fz_new_stext_device(fz_context *ctx, fz_stext_page *page, const fz_stext_options *options)
{
	fz_device *dev = __real_fz_new_stext_device(ctx, page, options);

	reader = dev;
	read_page = page;
	close_reader = dev->close_device;
	dev->close_device = close_and_put_right;
	return dev;
}
