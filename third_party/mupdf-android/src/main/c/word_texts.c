// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Writes the words of added text so that other readers find them (docs/adr/0078-fonts-for-added-text.md).
//
// Readers find the words of a page by the glyphs drawn, and guess where a script joins letters or draws some before the
// ones they follow: a Hindi word came out in the order it is drawn in. The format has ActualText for it, which MuPDF reads
// and does not write. So such a word is written between two marks of its own here, with its letters as they were typed.
//
// Words that run right to left are drawn from left to right instead, as most programs write them. Chrome's reader turns
// such words round whatever the order they are drawn in, and so does Poppler with an ActualText, so both read the letters
// backwards when a word is drawn from right to left, as MuPDF does.

#include "text_fonts.h"

// What MuPDF writes into a page or a look with on this thread, and where to.
static _Thread_local fz_device *writer;
static _Thread_local fz_buffer *written;
// MuPDF's own functions, which it is written with.
static _Thread_local fz_device own;

// The names --wrap gives the function and its replacement.
fz_device *__real_pdf_new_pdf_device(fz_context *ctx, pdf_document *doc, fz_matrix topctm, pdf_obj *resources, fz_buffer *buf);
fz_device *__wrap_pdf_new_pdf_device(fz_context *ctx, pdf_document *doc, fz_matrix topctm, pdf_obj *resources, fz_buffer *buf);

static int is_space(int c)
{
	return c == ' ' || c == '\t' || c == 0xA0;
}

// Where the word or the space at at ends. What stands for no character of its own belongs to the one before.
static int end_of_word(const fz_text_span *span, int at, int *is_word)
{
	int i = at;

	*is_word = !is_space(span->items[at].ucs);
	while (++i < span->len)
		if (span->items[i].ucs > 0 && is_space(span->items[i].ucs) == *is_word)
			break;
	return i;
}

static int runs_backwards(const fz_text_span *span)
{
	return (span->bidi_level & 1) && span->wmode == 0;
}

// Whether readers may take the glyphs for other letters than these, or for these in another order.
static int needs_text(const fz_text_span *span, int from, int to)
{
	int i;

	if (runs_backwards(span) || span->font == NULL || span->font->t3procs != NULL)
		return 0;
	for (i = from; i < to; i++)
		if (span->items[i].gid < 0 || span->items[i].ucs < 0)
			return 1;
	return 0;
}

static int any_needs_care(const fz_text *text)
{
	const fz_text_span *span;
	int from, to, is_word;

	for (span = text->head; span != NULL; span = span->next)
	{
		if (runs_backwards(span))
			return 1;
		for (from = 0; from < span->len; from = to)
		{
			to = end_of_word(span, from, &is_word);
			if (is_word && needs_text(span, from, to))
				return 1;
		}
	}
	return 0;
}

static void append_letters(fz_context *ctx, fz_buffer *out, const fz_text_item *items, int len)
{
	int i;

	fz_append_string(ctx, out, "/Span <</ActualText <feff");
	for (i = 0; i < len; i++)
		if (items[i].ucs > 0)
			append_utf16(ctx, out, items[i].ucs);
	fz_append_string(ctx, out, ">>> BDC\n");
}

// Draws the word or space part from left to right.
static void fill_turned(fz_context *ctx, fz_device *dev, fz_text *one, fz_matrix ctm, fz_colorspace *cs, const float *color, float alpha, fz_color_params params)
{
	fz_text_span *part = one->head;
	fz_text_item *items = part->items;
	fz_text_item *turned = fz_malloc_array(ctx, part->len, fz_text_item);
	int i;

	for (i = 0; i < part->len; i++)
		turned[i] = items[part->len - 1 - i];
	part->items = turned;
	fz_try(ctx)
		own.fill_text(ctx, dev, one, ctm, cs, color, alpha, params);
	fz_always(ctx)
	{
		part->items = items;
		fz_free(ctx, turned);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}

// Draws text word by word where words are marked, as marks must stand between two of them inside one block of text: a part
// without letters comes first, which has MuPDF open the block and settle color, place and font.
static void fill_words(fz_context *ctx, fz_device *dev, const fz_text *text, fz_matrix ctm, fz_colorspace *cs, const float *color, float alpha, fz_color_params params)
{
	const fz_text_span *span;

	if (dev != writer || !draws_known_letters() || !any_needs_care(text))
	{
		own.fill_text(ctx, dev, text, ctm, cs, color, alpha, params);
		return;
	}
	for (span = text->head; span != NULL; span = span->next)
	{
		fz_text_span part = *span;
		fz_text one = { 1, &part, &part };
		int from, to, is_word;

		part.next = NULL;
		part.len = 0;
		own.fill_text(ctx, dev, &one, ctm, cs, color, alpha, params);
		for (from = 0; from < span->len; from = to)
		{
			int marked;

			to = end_of_word(span, from, &is_word);
			marked = is_word && needs_text(span, from, to);
			part.items = span->items + from;
			part.len = to - from;
			if (marked)
				append_letters(ctx, written, part.items, part.len);
			if (runs_backwards(span))
				fill_turned(ctx, dev, &one, ctm, cs, color, alpha, params);
			else
				own.fill_text(ctx, dev, &one, ctm, cs, color, alpha, params);
			if (marked)
				fz_append_string(ctx, written, "EMC\n");
		}
	}
}

// What follows goes into a form of its own, not where written says: it is left as MuPDF writes it.
static void leave_alone(fz_device *dev)
{
	if (dev == writer)
		writer = NULL;
}

static void leave_group(fz_context *ctx, fz_device *dev, fz_rect area, fz_colorspace *cs, int isolated, int knockout, int blendmode, float alpha)
{
	leave_alone(dev);
	own.begin_group(ctx, dev, area, cs, isolated, knockout, blendmode, alpha);
}

static void leave_mask(fz_context *ctx, fz_device *dev, fz_rect area, int luminosity, fz_colorspace *cs, const float *color, fz_color_params params)
{
	leave_alone(dev);
	own.begin_mask(ctx, dev, area, luminosity, cs, color, params);
}

static int leave_tile(fz_context *ctx, fz_device *dev, fz_rect area, fz_rect view, float xstep, float ystep, fz_matrix ctm, int id, int doc_id)
{
	leave_alone(dev);
	return own.begin_tile(ctx, dev, area, view, xstep, ystep, ctm, id, doc_id);
}

fz_device *__wrap_pdf_new_pdf_device(fz_context *ctx, pdf_document *doc, fz_matrix topctm, pdf_obj *resources, fz_buffer *buf)
{
	fz_device *dev = __real_pdf_new_pdf_device(ctx, doc, topctm, resources, buf);

	writer = NULL;
	if (buf != NULL)
	{
		writer = dev;
		written = buf;
		own = *dev;
		dev->fill_text = fill_words;
		dev->begin_group = leave_group;
		dev->begin_mask = leave_mask;
		dev->begin_tile = leave_tile;
	}
	return dev;
}
