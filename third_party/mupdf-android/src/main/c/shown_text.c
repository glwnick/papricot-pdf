// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Writes the text of content again without some of its letters (docs/adr/0080-redaction.md).
//
// MuPDF's filter can leave out letters itself, but forgets the room the first of them took if others come before it, so the rest
// of the line moves; it also takes the spacing in text that is stretched for something else. So letters go before it sees them:
// a space of the same width stands in their place, and where the filter would get spaces wrong, each piece of a line is
// given to it alone, which it puts where it belongs.

#include "shown_text.h"

#include <math.h>

// What decides how far a letter moves the ones after it.
typedef struct
{
	pdf_font_desc *font;
	float size, char_space, word_space, scale, rise, leading;
	int render;
} text_look;

typedef struct saved_look saved_look;
struct saved_look
{
	saved_look *next;
	text_look look;
};

typedef struct tracker tracker;
struct tracker
{
	tracker *next;
	pdf_document *doc;
	pdf_processor before;
	is_letter_gone_fn *is_gone;
	void *arg;
	text_look look;
	saved_look *saved;
	// Lines go straight across and are large enough for the filter's reckoning.
	int is_plain;
	// Between BT and ET, text that clips lost letters, or was shown.
	int lost_clip, has_clip;
};

static _Thread_local tracker *top;

#define BEFORE top->before

static void drop_saved(fz_context *ctx, tracker *t)
{
	saved_look *saved = t->saved;

	t->saved = saved->next;
	pdf_drop_font(ctx, saved->look.font);
	fz_free(ctx, saved);
}

static void text_q(fz_context *ctx, pdf_processor *proc)
{
	saved_look *saved = fz_malloc_struct(ctx, saved_look);

	saved->look = top->look;
	pdf_keep_font(ctx, saved->look.font);
	saved->next = top->saved;
	top->saved = saved;
	BEFORE.op_q(ctx, proc);
}

static void text_Q(fz_context *ctx, pdf_processor *proc)
{
	if (top->saved)
	{
		pdf_drop_font(ctx, top->look.font);
		top->look = top->saved->look;
		pdf_keep_font(ctx, top->look.font);
		drop_saved(ctx, top);
	}
	BEFORE.op_Q(ctx, proc);
}

static void text_BT(fz_context *ctx, pdf_processor *proc)
{
	top->is_plain = 1;
	top->lost_clip = top->has_clip = 0;
	BEFORE.op_BT(ctx, proc);
}

static void text_ET(fz_context *ctx, pdf_processor *proc)
{
	BEFORE.op_ET(ctx, proc);
	// Nothing is left to show through, which is not the same as no clip.
	if (top->lost_clip && !top->has_clip)
	{
		BEFORE.op_re(ctx, proc, 0, 0, 0, 0);
		BEFORE.op_W(ctx, proc);
		BEFORE.op_n(ctx, proc);
	}
	top->lost_clip = top->has_clip = 0;
}

static void text_Tm(fz_context *ctx, pdf_processor *proc, float a, float b, float c, float d, float e, float f)
{
	top->is_plain = b == 0 && c == 0 && fabsf(a * d) > 0.01f;
	BEFORE.op_Tm(ctx, proc, a, b, c, d, e, f);
}

static void text_Tf(fz_context *ctx, pdf_processor *proc, const char *name, pdf_font_desc *font, float size)
{
	pdf_keep_font(ctx, font);
	pdf_drop_font(ctx, top->look.font);
	top->look.font = font;
	top->look.size = size;
	BEFORE.op_Tf(ctx, proc, name, font, size);
}

static void text_Tc(fz_context *ctx, pdf_processor *proc, float space)
{
	top->look.char_space = space;
	BEFORE.op_Tc(ctx, proc, space);
}

static void text_Tw(fz_context *ctx, pdf_processor *proc, float space)
{
	top->look.word_space = space;
	BEFORE.op_Tw(ctx, proc, space);
}

static void text_Tz(fz_context *ctx, pdf_processor *proc, float percent)
{
	top->look.scale = percent / 100;
	BEFORE.op_Tz(ctx, proc, percent);
}

static void text_Ts(fz_context *ctx, pdf_processor *proc, float rise)
{
	top->look.rise = rise;
	BEFORE.op_Ts(ctx, proc, rise);
}

static void text_TL(fz_context *ctx, pdf_processor *proc, float leading)
{
	top->look.leading = leading;
	BEFORE.op_TL(ctx, proc, leading);
}

static void text_TD(fz_context *ctx, pdf_processor *proc, float x, float y)
{
	top->look.leading = -y;
	BEFORE.op_TD(ctx, proc, x, y);
}

static void text_Tr(fz_context *ctx, pdf_processor *proc, int render)
{
	top->look.render = render;
	BEFORE.op_Tr(ctx, proc, render);
}

// How far the letter moves what follows, as a number between the strings of a TJ.
static float room_of(fz_context *ctx, const text_look *look, int cid, int is_space)
{
	float width = look->font->wmode ? pdf_lookup_vmtx(ctx, look->font, cid).w : (float)pdf_lookup_hmtx(ctx, look->font, cid).w;

	return -width - (look->char_space + (is_space ? look->word_space : 0)) * 1000 / look->size;
}

// Adds what is left of the string to array.
static void add_left(fz_context *ctx, tracker *t, unsigned char *text, size_t len, pdf_obj *array)
{
	const text_look *look = &t->look;
	unsigned char *end = text + len, *sent = text;

	while (text < end)
	{
		unsigned int code;
		int size = pdf_decode_cmap(look->font->encoding, text, end, &code);
		int cid = pdf_lookup_cmap(look->font->encoding, code);
		int is_gone = cid >= 0 && t->is_gone(ctx, t->arg, cid);
		if (look->render >= 4)
			*(is_gone ? &t->lost_clip : &t->has_clip) = 1;
		if (is_gone)
		{
			if (text > sent)
				pdf_array_push_string(ctx, array, (char *)sent, text - sent);
			if (look->size != 0)
				pdf_array_push_real(ctx, array, room_of(ctx, look, cid, code == 32 && size == 1));
			sent = text + size;
		}
		text += size;
	}
	if (end > sent)
		pdf_array_push_string(ctx, array, (char *)sent, end - sent);
}

static void write_text(fz_context *ctx, tracker *t, pdf_processor *proc, pdf_obj *array)
{
	int i, n = pdf_array_len(ctx, array);
	pdf_obj *move = NULL;

	if (t->is_plain && t->look.scale == 1)
	{
		t->before.op_TJ(ctx, proc, array);
		return;
	}
	fz_var(move);
	fz_try(ctx)
		for (i = 0; i < n; i++)
		{
			pdf_obj *item = pdf_array_get(ctx, array, i);
			if (pdf_is_string(ctx, item))
			{
				size_t len;
				const char *text = pdf_to_string(ctx, item, &len);
				t->before.op_Tj(ctx, proc, (char *)text, len);
				continue;
			}
			move = pdf_new_array(ctx, t->doc, 1);
			pdf_array_push(ctx, move, item);
			t->before.op_TJ(ctx, proc, move);
			pdf_drop_obj(ctx, move);
			move = NULL;
		}
	fz_always(ctx)
		pdf_drop_obj(ctx, move);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void text_TJ(fz_context *ctx, pdf_processor *proc, pdf_obj *text)
{
	tracker *t = top;
	pdf_obj *array;
	int i, n = pdf_array_len(ctx, text);

	if (!t->look.font)
	{
		BEFORE.op_TJ(ctx, proc, text);
		return;
	}
	array = pdf_new_array(ctx, t->doc, n);
	fz_try(ctx)
	{
		for (i = 0; i < n; i++)
		{
			pdf_obj *item = pdf_array_get(ctx, text, i);
			if (pdf_is_string(ctx, item))
				add_left(ctx, t, (unsigned char *)pdf_to_str_buf(ctx, item), pdf_to_str_len(ctx, item), array);
			else
				pdf_array_push_real(ctx, array, pdf_to_real(ctx, item));
		}
		write_text(ctx, t, proc, array);
	}
	fz_always(ctx)
		pdf_drop_obj(ctx, array);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void text_Tj(fz_context *ctx, pdf_processor *proc, char *text, size_t len)
{
	tracker *t = top;
	pdf_obj *array;

	if (!t->look.font)
	{
		BEFORE.op_Tj(ctx, proc, text, len);
		return;
	}
	array = pdf_new_array(ctx, t->doc, 1);
	fz_try(ctx)
	{
		add_left(ctx, t, (unsigned char *)text, len, array);
		// The same as before, which needs no array.
		if (pdf_array_len(ctx, array) == 1 && pdf_is_string(ctx, pdf_array_get(ctx, array, 0)))
			t->before.op_Tj(ctx, proc, text, len);
		else
			write_text(ctx, t, proc, array);
	}
	fz_always(ctx)
		pdf_drop_obj(ctx, array);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void text_squote(fz_context *ctx, pdf_processor *proc, char *text, size_t len)
{
	BEFORE.op_Tstar(ctx, proc);
	text_Tj(ctx, proc, text, len);
}

static void text_dquote(fz_context *ctx, pdf_processor *proc, float word_space, float char_space, char *text, size_t len)
{
	text_Tw(ctx, proc, word_space);
	text_Tc(ctx, proc, char_space);
	text_squote(ctx, proc, text, len);
}

static void drop_tracker(fz_context *ctx, pdf_processor *proc)
{
	tracker *t = top;

	top = t->next;
	while (t->saved)
		drop_saved(ctx, t);
	pdf_drop_font(ctx, t->look.font);
	t->before.drop_processor(ctx, proc);
	fz_free(ctx, t);
}

// Begins with the look text has where the content is drawn, which MuPDF's filter does not ask for. The font is not taken over:
// text shown without naming one is left out by the filter.
static void take_over(fz_context *ctx, tracker *t, pdf_processor *filter)
{
	const text_look *from = &t->next->look;

	t->look.char_space = from->char_space;
	t->look.word_space = from->word_space;
	t->look.scale = from->scale;
	t->look.rise = from->rise;
	t->look.leading = from->leading;
	t->look.render = from->render;
	t->before.op_Tc(ctx, filter, from->char_space);
	t->before.op_Tw(ctx, filter, from->word_space);
	t->before.op_Tz(ctx, filter, from->scale * 100);
	t->before.op_Ts(ctx, filter, from->rise);
	t->before.op_TL(ctx, filter, from->leading);
	t->before.op_Tr(ctx, filter, from->render);
}

void leave_out_letters(fz_context *ctx, pdf_document *doc, pdf_processor *filter, int is_part, is_letter_gone_fn *is_gone, void *arg)
{
	tracker *t = fz_malloc_struct(ctx, tracker);

	t->doc = doc;
	t->before = *filter;
	t->is_gone = is_gone;
	t->arg = arg;
	t->look.scale = 1;
	t->is_plain = 1;
	t->next = top;
	top = t;
	filter->drop_processor = drop_tracker;
	filter->op_q = text_q;
	filter->op_Q = text_Q;
	filter->op_BT = text_BT;
	filter->op_ET = text_ET;
	filter->op_Tm = text_Tm;
	filter->op_Tf = text_Tf;
	filter->op_Tc = text_Tc;
	filter->op_Tw = text_Tw;
	filter->op_Tz = text_Tz;
	filter->op_Tr = text_Tr;
	filter->op_Ts = text_Ts;
	filter->op_TL = text_TL;
	filter->op_TD = text_TD;
	filter->op_TJ = text_TJ;
	filter->op_Tj = text_Tj;
	filter->op_squote = text_squote;
	filter->op_dquote = text_dquote;
	if (is_part && t->next)
		take_over(ctx, t, filter);
}
