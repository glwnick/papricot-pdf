// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Takes what lies under marks out of a page's content (docs/adr/0080-redaction.md).
//
// MuPDF redacts too, but leaves much where it was: what patterns, soft masks and letters drawn by content of their own show, a shape
// only part of which is marked, and words written beside the content that say what it shows. Here MuPDF's sanitizing filter
// writes the content again, as for hidden layers (hidden_layers.c), with functions before its own that cut each thing at the
// marks: letters go one by one, pictures lose their samples, shapes their outline, and whatever a page draws through another
// object is drawn from a copy without what is marked.
//
// The content is gone through twice. Words that stand for a piece of content are written before it, so the first time only
// finds out which pieces lose something, and the second one writes.

#include "redacting.h"
#include "compressing.h"
#include "shown_text.h"

#include <math.h>
#include <string.h>

// How deep forms may lie in each other, and how many are copied for one page: only a document made to keep readers busy has more.
#define MAX_DEPTH 64
#define MAX_COPIES 20000
// How far up a document's structure descriptions are looked for.
#define MAX_STRUCTURE_DEPTH 64
// A letter or shape goes if a mark reaches past this share of it.
#define EDGE_SHARE 0.2f
// A pattern of which one mark touches more tiles is a texture, which says nothing.
#define MAX_TILES 16
// Where a tile's marked part is looked for in others.
#define MAX_OTHER_TILES 64

// How a fill or stroke is painted, if not with a mere color.
typedef struct
{
	char *name;
	pdf_pattern *pattern;
	int n;
	float color[FZ_MAX_COLORS];
	// It is painted with a gradient whose own numbers draw a picture, and the gradient's number.
	int is_mesh;
	int gradient;
} paint;

typedef struct graphics graphics;
struct graphics
{
	graphics *next;
	fz_matrix ctm;
	// For filling, and for stroking.
	paint paints[2];
	pdf_obj *font;
};

// One stream of content being written again.
typedef struct stream stream;
struct stream
{
	stream *next;
	pdf_processor *proc;
	// The functions of MuPDF's filter, which those below stand before.
	pdf_processor filter;
	fz_matrix base;
	graphics *gs;
	// The structure elements its pieces belong to, and how many pieces were open when it began.
	pdf_obj *descriptions;
	int floor;
	// Holds what is drawn instead of something of the document's, by name.
	pdf_obj *extra;
	path_steps path;
	char clip;
	// The font of the graphics state dictionary being read.
	pdf_obj *state_font;
};

typedef struct
{
	int num;
	unsigned char lost[LETTER_BYTES];
} drawn_font;

// A letter that goes: its place in the text shown by which operator.
typedef struct
{
	int show, letter;
} gone_letter;

struct redaction
{
	pdf_document *doc;
	const area *marks;
	int mark_len;
	fz_rect box;
	stream *top;
	// The forms being copied, each drawn by the one before.
	int inside[MAX_DEPTH];
	int depth, copies;
	// A pattern's tile is read next, which begins as if nothing drew it.
	int is_tile;
	// Only finding out, not writing.
	int looking;
	int touched;
	// Which pieces of marked content lose something, by the order they begin in, and which of them are open.
	unsigned char *pieces;
	int piece_len, piece_max;
	int *open;
	int open_len, open_max;
	int *replaced;
	int replaced_len, replaced_max;
	drawn_font *fonts;
	int font_len, font_max;
	// The letters found under marks, in the order they are shown; the place in it, and that of the letter now shown.
	gone_letter *gone;
	int gone_len, gone_max, gone_at;
	int show, letter;
	// The letter MuPDF's filter is asking about.
	fz_font *font;
	int gid;
	// How the content now being read is written.
	pdf_filter_options *options;
	// What the marks are painted in.
	const int *colors;
};

static _Thread_local redaction *active;

// The names --wrap gives the functions and their replacements.
pdf_obj *__real_pdf_filter_xobject_instance(fz_context *ctx, pdf_obj *form, pdf_obj *resources, fz_matrix transform, pdf_filter_options *options, pdf_cycle_list *cycle_up);
pdf_obj *__wrap_pdf_filter_xobject_instance(fz_context *ctx, pdf_obj *form, pdf_obj *resources, fz_matrix transform, pdf_filter_options *options, pdf_cycle_list *cycle_up);
float __real_fz_advance_glyph(fz_context *ctx, fz_font *font, int gid, int wmode);
float __wrap_fz_advance_glyph(fz_context *ctx, fz_font *font, int gid, int wmode);

float __wrap_fz_advance_glyph(fz_context *ctx, fz_font *font, int gid, int wmode)
{
	// The filter asks how wide a letter is right before it asks whether it goes, and only then says which it is.
	if (active)
	{
		active->font = font;
		active->gid = gid;
	}
	return __real_fz_advance_glyph(ctx, font, gid, wmode);
}

redaction *new_redaction(fz_context *ctx, pdf_document *doc)
{
	redaction *work = fz_malloc_struct(ctx, redaction);

	work->doc = pdf_keep_document(ctx, doc);
	return work;
}

void drop_redaction(fz_context *ctx, redaction *work)
{
	if (!work)
		return;
	pdf_drop_document(ctx, work->doc);
	fz_free(ctx, work->pieces);
	fz_free(ctx, work->open);
	fz_free(ctx, work->replaced);
	fz_free(ctx, work->fonts);
	fz_free(ctx, work->gone);
	fz_free(ctx, work);
}

int replaced_count(const redaction *work)
{
	return work->replaced_len;
}

int replaced_number(const redaction *work, int at)
{
	return work->replaced[at];
}

int drawn_font_count(const redaction *work)
{
	return work->font_len;
}

int drawn_font_number(const redaction *work, int at)
{
	return work->fonts[at].num;
}

const unsigned char *lost_letters(const redaction *work, int at)
{
	return work->fonts[at].lost;
}

static void add_replaced(fz_context *ctx, redaction *work, int num)
{
	int i;

	if (!num || work->looking)
		return;
	for (i = 0; i < work->replaced_len; i++)
		if (work->replaced[i] == num)
			return;
	if (work->replaced_len == work->replaced_max)
	{
		int max = work->replaced_max ? work->replaced_max * 2 : 16;
		work->replaced = fz_realloc_array(ctx, work->replaced, max, int);
		work->replaced_max = max;
	}
	work->replaced[work->replaced_len++] = num;
}

// Remembers that a letter drawn by content of its own is gone from here.
static void add_lost_letter(fz_context *ctx, redaction *work, int num, int letter)
{
	int i;

	if (!num || letter < 0 || letter >= LETTER_BYTES * 8)
		return;
	for (i = 0; i < work->font_len && work->fonts[i].num != num; i++)
		;
	if (i == work->font_len)
	{
		if (work->font_len == work->font_max)
		{
			int max = work->font_max ? work->font_max * 2 : 8;
			work->fonts = fz_realloc_array(ctx, work->fonts, max, drawn_font);
			work->font_max = max;
		}
		memset(&work->fonts[i], 0, sizeof work->fonts[i]);
		work->fonts[i].num = num;
		work->font_len++;
	}
	work->fonts[i].lost[letter >> 3] |= 1 << (letter & 7);
}

static int is_marked(const redaction *work, fz_quad quad)
{
	fz_rect box = fz_rect_from_quad(quad);
	int i;

	if (box.x0 > work->box.x1 || box.x1 < work->box.x0 || box.y0 > work->box.y1 || box.y1 < work->box.y0)
		return 0;
	for (i = 0; i < work->mark_len; i++)
		if (areas_meet(&work->marks[i], &quad))
			return 1;
	return 0;
}

static fz_quad moved_rect(fz_rect rect, fz_matrix matrix)
{
	return fz_transform_quad(fz_quad_from_rect(rect), matrix);
}

// The marks that meet quad, as matrix, which leads to the page, is taken back; NULL if there are none or it cannot be.
static area *marks_on(fz_context *ctx, const redaction *work, fz_quad quad, fz_matrix matrix, int *count)
{
	fz_matrix back;
	area *found;
	int i;

	*count = 0;
	if (fz_try_invert_matrix(&back, matrix) || !is_marked(work, quad))
		return NULL;
	found = fz_malloc_array(ctx, work->mark_len, area);
	for (i = 0; i < work->mark_len; i++)
		if (areas_meet(&work->marks[i], &quad))
			found[(*count)++] = moved_area(&work->marks[i], back);
	return found;
}

// Something of what is open is gone.
static void touch(redaction *work)
{
	int i;

	work->touched = 1;
	if (work->looking)
		for (i = 0; i < work->open_len; i++)
			work->pieces[work->open[i]] = 1;
}

static void drop_paint(fz_context *ctx, paint *with)
{
	fz_free(ctx, with->name);
	pdf_drop_pattern(ctx, with->pattern);
	memset(with, 0, sizeof *with);
}

static void push_graphics(fz_context *ctx, stream *s)
{
	graphics *gs = fz_malloc_struct(ctx, graphics);
	int i;

	gs->next = s->gs;
	if (s->gs)
	{
		gs->ctm = s->gs->ctm;
		gs->font = s->gs->font;
	}
	else
		gs->ctm = s->base;
	fz_try(ctx)
		for (i = 0; s->gs && i < 2; i++)
		{
			const paint *from = &s->gs->paints[i];
			if (from->name)
				gs->paints[i].name = fz_strdup(ctx, from->name);
			gs->paints[i].pattern = pdf_keep_pattern(ctx, from->pattern);
			gs->paints[i].n = from->n;
			gs->paints[i].is_mesh = from->is_mesh;
			gs->paints[i].gradient = from->gradient;
			memcpy(gs->paints[i].color, from->color, sizeof from->color);
		}
	fz_catch(ctx)
	{
		drop_paint(ctx, &gs->paints[0]);
		drop_paint(ctx, &gs->paints[1]);
		fz_free(ctx, gs);
		fz_rethrow(ctx);
	}
	s->gs = gs;
}

static void pop_graphics(fz_context *ctx, stream *s)
{
	graphics *gs = s->gs;

	s->gs = gs->next;
	drop_paint(ctx, &gs->paints[0]);
	drop_paint(ctx, &gs->paints[1]);
	fz_free(ctx, gs);
}

// Puts value among the resources the stream may name, and writes its name there to name.
static void add_extra(fz_context *ctx, stream *s, pdf_obj *key, pdf_obj *value, char *name, int size)
{
	pdf_obj *kind = pdf_dict_get(ctx, s->extra, key);
	int i;

	if (!kind)
		kind = pdf_dict_put_dict(ctx, s->extra, key, 4);
	for (i = 1; ; i++)
	{
		fz_snprintf(name, size, "Rd%d", i);
		if (!pdf_lookup_resource(ctx, s->proc->rstack, key, name))
			break;
	}
	pdf_dict_puts(ctx, kind, name, value);
}

static void forget(fz_context *ctx, pdf_obj *dict, const char *key)
{
	if (pdf_dict_gets(ctx, dict, key))
		pdf_dict_dels(ctx, dict, key);
}

// Takes out what the element and those around it say in place of what they hold. Words for a whole may well say what one
// of its parts did.
static void forget_descriptions(fz_context *ctx, pdf_obj *element)
{
	int depth;

	for (depth = 0; depth < MAX_STRUCTURE_DEPTH && pdf_is_dict(ctx, element); depth++)
	{
		if (pdf_name_eq(ctx, pdf_dict_get(ctx, element, PDF_NAME(Type)), PDF_NAME(StructTreeRoot)))
			return;
		forget(ctx, element, "Alt");
		forget(ctx, element, "ActualText");
		forget(ctx, element, "E");
		forget(ctx, element, "T");
		if (pdf_is_dict(ctx, pdf_dict_get(ctx, element, PDF_NAME(A))))
			forget(ctx, pdf_dict_get(ctx, element, PDF_NAME(A)), "Summary");
		element = pdf_dict_get(ctx, element, PDF_NAME(P));
	}
}

// Adds what old names and made does not. Forms, patterns and fonts that are kept may use what they do not name themselves.
static void keep_resources(fz_context *ctx, pdf_obj *made, pdf_obj *old)
{
	int i, j, n = pdf_dict_len(ctx, old);

	for (i = 0; made && i < n; i++)
	{
		pdf_obj *key = pdf_dict_get_key(ctx, old, i), *from = pdf_dict_get_val(ctx, old, i), *to;
		if (!pdf_is_dict(ctx, from))
			continue;
		to = pdf_dict_get(ctx, made, key);
		if (!to)
			to = pdf_dict_put_dict(ctx, made, key, pdf_dict_len(ctx, from));
		for (j = 0; j < pdf_dict_len(ctx, from); j++)
		{
			pdf_obj *name = pdf_dict_get_key(ctx, from, j);
			if (!pdf_dict_get(ctx, to, name))
				pdf_dict_put(ctx, to, name, pdf_dict_get_val(ctx, from, j));
		}
	}
}

// What a form or pattern says besides what it draws, where its whole old content may be.
static void forget_origins(fz_context *ctx, pdf_obj *form)
{
	forget(ctx, form, "PieceInfo");
	forget(ctx, form, "Metadata");
	forget(ctx, form, "Ref");
	forget(ctx, form, "OPI");
	forget(ctx, form, "LastModified");
}

static pdf_obj *new_empty_form(fz_context *ctx, pdf_document *doc, pdf_obj *form)
{
	pdf_obj *copy = pdf_add_object_drop(ctx, doc, pdf_copy_dict(ctx, form));
	fz_buffer *nothing = NULL;

	fz_var(nothing);
	fz_try(ctx)
	{
		nothing = fz_new_buffer(ctx, 1);
		pdf_update_stream(ctx, doc, copy, nothing, 0);
		forget(ctx, copy, "Resources");
		forget_origins(ctx, copy);
	}
	fz_always(ctx)
		fz_drop_buffer(ctx, nothing);
	fz_catch(ctx)
	{
		pdf_drop_obj(ctx, copy);
		fz_rethrow(ctx);
	}
	return copy;
}

// The filter asks for a copy of each form the content draws: it gets the form itself if no mark reaches it.
pdf_obj *__wrap_pdf_filter_xobject_instance(fz_context *ctx, pdf_obj *form, pdf_obj *resources, fz_matrix transform, pdf_filter_options *options, pdf_cycle_list *cycle_up)
{
	redaction *work = active;
	pdf_obj *copy = NULL, *none = NULL;
	fz_matrix matrix;
	fz_rect box = pdf_dict_get_rect(ctx, form, PDF_NAME(BBox));
	int i, num = pdf_to_num(ctx, form);

	if (!work)
		return __real_pdf_filter_xobject_instance(ctx, form, resources, transform, options, cycle_up);
	matrix = fz_concat(pdf_dict_get_matrix(ctx, form, PDF_NAME(Matrix)), transform);
	// MuPDF draws nothing of one that does not say how large it is, but other readers draw all of it.
	if (!fz_is_empty_rect(box) && !is_marked(work, moved_rect(box, matrix)))
		return pdf_keep_obj(ctx, form);
	add_replaced(ctx, work, num);
	// One that draws itself is not drawn again by readers either.
	for (i = 0; i < work->depth; i++)
		if (num && work->inside[i] == num)
			return new_empty_form(ctx, work->doc, form);
	if (work->depth >= MAX_DEPTH || work->copies >= MAX_COPIES)
	{
		touch(work);
		return new_empty_form(ctx, work->doc, form);
	}
	work->inside[work->depth++] = num;
	work->copies++;
	fz_var(none);
	fz_try(ctx)
	{
		if (!resources)
			resources = none = pdf_new_dict(ctx, work->doc, 1);
		copy = __real_pdf_filter_xobject_instance(ctx, form, resources, transform, options, cycle_up);
	}
	fz_always(ctx)
	{
		pdf_drop_obj(ctx, none);
		work->depth--;
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	fz_try(ctx)
	{
		forget_origins(ctx, copy);
		if (!work->looking)
			keep_resources(ctx, pdf_dict_get(ctx, copy, PDF_NAME(Resources)), pdf_dict_get(ctx, form, PDF_NAME(Resources)));
	}
	fz_catch(ctx)
	{
		pdf_drop_obj(ctx, copy);
		fz_rethrow(ctx);
	}
	return copy;
}

/* The functions before those of MuPDF's filter. */

#define STREAM active->top
#define FILTER active->top->filter

static void op_q(fz_context *ctx, pdf_processor *proc)
{
	push_graphics(ctx, STREAM);
	FILTER.op_q(ctx, proc);
}

static void op_Q(fz_context *ctx, pdf_processor *proc)
{
	if (STREAM->gs->next)
		pop_graphics(ctx, STREAM);
	FILTER.op_Q(ctx, proc);
}

static void op_cm(fz_context *ctx, pdf_processor *proc, float a, float b, float c, float d, float e, float f)
{
	STREAM->gs->ctm = fz_concat(fz_make_matrix(a, b, c, d, e, f), STREAM->gs->ctm);
	FILTER.op_cm(ctx, proc, a, b, c, d, e, f);
}

/* Marked content */

static void begin_piece(fz_context *ctx, redaction *work)
{
	if (work->open_len == work->open_max)
	{
		int max = work->open_max ? work->open_max * 2 : 32;
		work->open = fz_realloc_array(ctx, work->open, max, int);
		work->open_max = max;
	}
	if (work->piece_len == work->piece_max)
	{
		int max = work->piece_max ? work->piece_max * 2 : 64;
		work->pieces = fz_realloc_array(ctx, work->pieces, max, unsigned char);
		memset(work->pieces + work->piece_max, 0, max - work->piece_max);
		work->piece_max = max;
	}
	work->open[work->open_len++] = work->piece_len++;
}

static int next_piece_loses(const redaction *work)
{
	return !work->looking && work->piece_len < work->piece_max && work->pieces[work->piece_len];
}

static void op_BMC(fz_context *ctx, pdf_processor *proc, const char *tag)
{
	FILTER.op_BMC(ctx, proc, tag);
	begin_piece(ctx, active);
}

// Named properties are an object of their own, which other names may lead to.
static void forget_words(fz_context *ctx, pdf_obj *properties)
{
	if (active->looking)
		return;
	forget(ctx, properties, "Alt");
	forget(ctx, properties, "ActualText");
	forget(ctx, properties, "E");
}

// Only what places a piece in the document's structure is written again of what is said about it.
static pdf_obj *without_words(fz_context *ctx, pdf_document *doc, pdf_obj *properties)
{
	pdf_obj *made = pdf_new_dict(ctx, doc, 2);

	fz_try(ctx)
	{
		if (pdf_dict_get(ctx, properties, PDF_NAME(MCID)))
			pdf_dict_put_int(ctx, made, PDF_NAME(MCID), pdf_dict_get_int(ctx, properties, PDF_NAME(MCID)));
	}
	fz_catch(ctx)
	{
		pdf_drop_obj(ctx, made);
		fz_rethrow(ctx);
	}
	return made;
}

static void op_BDC(fz_context *ctx, pdf_processor *proc, const char *tag, pdf_obj *raw, pdf_obj *cooked)
{
	pdf_obj *element, *bare = NULL;

	if (!next_piece_loses(active) || !strcmp(tag, "OC"))
		FILTER.op_BDC(ctx, proc, tag, raw, cooked);
	else
	{
		forget_words(ctx, cooked);
		element = pdf_dict_get(ctx, cooked, PDF_NAME(MCID));
		if (pdf_is_int(ctx, element))
			forget_descriptions(ctx, pdf_array_get(ctx, STREAM->descriptions, pdf_to_int(ctx, element)));
		bare = without_words(ctx, active->doc, cooked);
		fz_try(ctx)
			FILTER.op_BDC(ctx, proc, tag, bare, bare);
		fz_always(ctx)
			pdf_drop_obj(ctx, bare);
		fz_catch(ctx)
			fz_rethrow(ctx);
	}
	begin_piece(ctx, active);
}

static void op_EMC(fz_context *ctx, pdf_processor *proc)
{
	FILTER.op_EMC(ctx, proc);
	if (active->open_len > STREAM->floor)
		active->open_len--;
}

// Says something about a place, of which nobody knows how large it is.
static void op_DP(fz_context *ctx, pdf_processor *proc, const char *tag, pdf_obj *raw, pdf_obj *cooked)
{
	pdf_obj *bare;

	forget_words(ctx, cooked);
	bare = without_words(ctx, active->doc, cooked);
	fz_try(ctx)
		FILTER.op_DP(ctx, proc, tag, bare, bare);
	fz_always(ctx)
		pdf_drop_obj(ctx, bare);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

/* Patterns */

typedef void pattern_fn(fz_context *ctx, pdf_processor *proc, const char *name, pdf_pattern *pat, int n, float *color);

static int fits_in(fz_rect inner, fz_rect outer)
{
	return inner.x0 >= outer.x0 && inner.y0 >= outer.y0 && inner.x1 <= outer.x1 && inner.y1 <= outer.y1;
}

// Whether what a mark covers of a tile, part in the pattern's space, is also shown by another tile that no mark reaches.
static int is_shown_elsewhere(const redaction *work, const pdf_pattern *pattern, fz_matrix matrix, fz_rect part, fz_rect shown)
{
	float dx = fabsf(pattern->xstep), dy = fabsf(pattern->ystep);
	int i, j, left, right, down, up;

	if (fz_is_empty_rect(shown) || dx <= 0 || dy <= 0)
		return 0;
	left = (int)fz_clamp(ceilf((shown.x0 - part.x0) / dx), -MAX_OTHER_TILES, MAX_OTHER_TILES);
	right = (int)fz_clamp(floorf((shown.x1 - part.x1) / dx), -MAX_OTHER_TILES, MAX_OTHER_TILES);
	down = (int)fz_clamp(ceilf((shown.y0 - part.y0) / dy), -MAX_OTHER_TILES, MAX_OTHER_TILES);
	up = (int)fz_clamp(floorf((shown.y1 - part.y1) / dy), -MAX_OTHER_TILES, MAX_OTHER_TILES);
	for (j = down; j <= up; j++)
		for (i = left; i <= right; i++)
		{
			fz_rect other = fz_translate_rect(part, i * dx, j * dy);
			if ((i || j) && fits_in(other, shown) && !is_marked(work, moved_rect(other, matrix)))
				return 1;
		}
	return 0;
}

// The marks that cover something of the pattern that is seen nowhere else, moved to its first tile; NULL if there are none.
static area *marks_on_tiles(fz_context *ctx, const redaction *work, const pdf_pattern *pattern, fz_matrix matrix, fz_rect shown, int *count)
{
	float dx = fabsf(pattern->xstep), dy = fabsf(pattern->ystep);
	area *found = NULL;
	fz_matrix back;
	int m, i, j, max = 0;

	*count = 0;
	if (fz_try_invert_matrix(&back, matrix) || fz_is_empty_rect(pattern->bbox))
		return NULL;
	if (!fz_is_empty_rect(shown))
		shown = fz_transform_rect(shown, back);
	if (dx <= 0)
		dx = pattern->bbox.x1 - pattern->bbox.x0;
	if (dy <= 0)
		dy = pattern->bbox.y1 - pattern->bbox.y0;
	fz_var(found);
	fz_try(ctx)
		for (m = 0; m < work->mark_len; m++)
		{
			area mark = moved_area(&work->marks[m], back);
			float left = ceilf((mark.box.x0 - pattern->bbox.x1) / dx), right = floorf((mark.box.x1 - pattern->bbox.x0) / dx);
			float down = ceilf((mark.box.y0 - pattern->bbox.y1) / dy), up = floorf((mark.box.y1 - pattern->bbox.y0) / dy);
			if (!fz_is_empty_rect(shown) && fz_is_empty_rect(fz_intersect_rect(shown, mark.box)))
				continue;
			if (!((right - left + 1) * (up - down + 1) <= MAX_TILES))
				continue;
			for (j = (int)down; j <= (int)up; j++)
				for (i = (int)left; i <= (int)right; i++)
				{
					fz_rect tile = fz_translate_rect(pattern->bbox, i * dx, j * dy);
					fz_quad quad = fz_quad_from_rect(tile);
					fz_rect part = fz_intersect_rect(tile, mark.box);
					if (!areas_meet(&mark, &quad) || is_shown_elsewhere(work, pattern, matrix, part, shown))
						continue;
					if (*count == max)
					{
						found = fz_realloc_array(ctx, found, max + MAX_TILES, area);
						max += MAX_TILES;
					}
					found[(*count)++] = moved_area(&mark, fz_concat(fz_translate(-i * dx, -j * dy), matrix));
				}
		}
	fz_catch(ctx)
	{
		fz_free(ctx, found);
		fz_rethrow(ctx);
	}
	return found;
}

static void bound_marks(redaction *work)
{
	int i;

	work->box = work->mark_len ? work->marks[0].box : fz_empty_rect;
	for (i = 1; i < work->mark_len; i++)
		work->box = fz_union_rect(work->box, work->marks[i].box);
}

// The pattern without what the marks on its tiles cover.
static pdf_obj *copy_pattern(fz_context *ctx, redaction *work, stream *s, pdf_pattern *pattern, const area *marks, int count)
{
	const area *page_marks = work->marks;
	int page_count = work->mark_len;
	pdf_obj *copy = NULL;

	work->marks = marks;
	work->mark_len = count;
	bound_marks(work);
	work->is_tile = 1;
	fz_try(ctx)
		copy = __wrap_pdf_filter_xobject_instance(ctx, pattern->contents, pattern->resources, s->base, work->options, NULL);
	fz_always(ctx)
	{
		work->is_tile = 0;
		work->marks = page_marks;
		work->mark_len = page_count;
		bound_marks(work);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return copy;
}

// Has the filter fill, or stroke, with the pattern now set, or with a copy of it if marks lie on what is painted, which is
// within shown on the page, or anywhere if that is empty.
static void settle_paint(fz_context *ctx, pdf_processor *proc, int stroke, fz_rect shown)
{
	stream *s = STREAM;
	paint *with = &s->gs->paints[stroke];
	pattern_fn *set = stroke ? FILTER.op_SC_pattern : FILTER.op_sc_pattern;
	pdf_obj *copy = NULL;
	area *marks;
	int count;

	if (!with->name || !with->pattern)
		return;
	marks = marks_on_tiles(ctx, active, with->pattern, fz_concat(with->pattern->matrix, s->base), shown, &count);
	fz_var(copy);
	fz_try(ctx)
	{
		if (count)
		{
			char name[24];
			copy = copy_pattern(ctx, active, s, with->pattern, marks, count);
			add_extra(ctx, s, PDF_NAME(Pattern), copy, name, sizeof name);
			set(ctx, proc, name, with->pattern, with->n, with->color);
		}
		else
			set(ctx, proc, with->name, with->pattern, with->n, with->color);
	}
	fz_always(ctx)
	{
		pdf_drop_obj(ctx, copy);
		fz_free(ctx, marks);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void set_pattern(fz_context *ctx, int stroke, const char *name, pdf_pattern *pattern, int n, const float *color)
{
	paint *with = &STREAM->gs->paints[stroke];

	drop_paint(ctx, with);
	with->name = fz_strdup(ctx, name);
	with->pattern = pdf_keep_pattern(ctx, pattern);
	with->n = fz_mini(n, FZ_MAX_COLORS);
	memcpy(with->color, color, with->n * sizeof *color);
}

// The filter hears of a pattern only once something is painted with it.
static void op_SC_pattern(fz_context *ctx, pdf_processor *proc, const char *name, pdf_pattern *pattern, int n, float *color)
{
	set_pattern(ctx, 1, name, pattern, n, color);
}

static void op_sc_pattern(fz_context *ctx, pdf_processor *proc, const char *name, pdf_pattern *pattern, int n, float *color)
{
	set_pattern(ctx, 0, name, pattern, n, color);
}

// Whether the numbers of a gradient draw a picture, rather than go from one color to another.
static int is_mesh(const fz_shade *shade)
{
	return shade->type != FZ_LINEAR && shade->type != FZ_RADIAL;
}

static void set_gradient(fz_context *ctx, pdf_processor *proc, int stroke, const char *name, const fz_shade *shade)
{
	paint *with = &STREAM->gs->paints[stroke];
	pdf_obj *pattern = pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(Pattern), name);

	drop_paint(ctx, with);
	with->is_mesh = is_mesh(shade);
	with->gradient = pdf_to_num(ctx, pdf_dict_get(ctx, pattern, PDF_NAME(Shading)));
}

static void op_SC_shade(fz_context *ctx, pdf_processor *proc, const char *name, fz_shade *shade)
{
	set_gradient(ctx, proc, 1, name, shade);
	FILTER.op_SC_shade(ctx, proc, name, shade);
}

static void op_sc_shade(fz_context *ctx, pdf_processor *proc, const char *name, fz_shade *shade)
{
	set_gradient(ctx, proc, 0, name, shade);
	FILTER.op_sc_shade(ctx, proc, name, shade);
}

#define SETS_COLOR(OP, STROKE, PARAMETERS, ARGUMENTS) \
	static void OP PARAMETERS \
	{ \
		drop_paint(ctx, &STREAM->gs->paints[STROKE]); \
		FILTER.OP ARGUMENTS; \
	}

SETS_COLOR(op_CS, 1, (fz_context *ctx, pdf_processor *proc, const char *name, fz_colorspace *cs), (ctx, proc, name, cs))
SETS_COLOR(op_cs, 0, (fz_context *ctx, pdf_processor *proc, const char *name, fz_colorspace *cs), (ctx, proc, name, cs))
SETS_COLOR(op_SC_color, 1, (fz_context *ctx, pdf_processor *proc, int n, float *color), (ctx, proc, n, color))
SETS_COLOR(op_sc_color, 0, (fz_context *ctx, pdf_processor *proc, int n, float *color), (ctx, proc, n, color))
SETS_COLOR(op_G, 1, (fz_context *ctx, pdf_processor *proc, float g), (ctx, proc, g))
SETS_COLOR(op_g, 0, (fz_context *ctx, pdf_processor *proc, float g), (ctx, proc, g))
SETS_COLOR(op_RG, 1, (fz_context *ctx, pdf_processor *proc, float r, float g, float b), (ctx, proc, r, g, b))
SETS_COLOR(op_rg, 0, (fz_context *ctx, pdf_processor *proc, float r, float g, float b), (ctx, proc, r, g, b))
SETS_COLOR(op_K, 1, (fz_context *ctx, pdf_processor *proc, float c, float m, float y, float k), (ctx, proc, c, m, y, k))
SETS_COLOR(op_k, 0, (fz_context *ctx, pdf_processor *proc, float c, float m, float y, float k), (ctx, proc, c, m, y, k))

/* Paths */

static void op_m(fz_context *ctx, pdf_processor *proc, float x, float y)
{
	add_step(ctx, &STREAM->path, 'm', x, y, 0, 0, 0, 0);
}

static void op_l(fz_context *ctx, pdf_processor *proc, float x, float y)
{
	add_step(ctx, &STREAM->path, 'l', x, y, 0, 0, 0, 0);
}

static void op_c(fz_context *ctx, pdf_processor *proc, float x1, float y1, float x2, float y2, float x3, float y3)
{
	add_step(ctx, &STREAM->path, 'c', x1, y1, x2, y2, x3, y3);
}

static void op_v(fz_context *ctx, pdf_processor *proc, float x2, float y2, float x3, float y3)
{
	add_step(ctx, &STREAM->path, 'v', x2, y2, x3, y3, 0, 0);
}

static void op_y(fz_context *ctx, pdf_processor *proc, float x1, float y1, float x3, float y3)
{
	add_step(ctx, &STREAM->path, 'y', x1, y1, x3, y3, 0, 0);
}

static void op_h(fz_context *ctx, pdf_processor *proc)
{
	add_step(ctx, &STREAM->path, 'h', 0, 0, 0, 0, 0, 0);
}

static void op_re(fz_context *ctx, pdf_processor *proc, float x, float y, float w, float h)
{
	add_step(ctx, &STREAM->path, 'r', x, y, w, h, 0, 0);
}

static void op_W(fz_context *ctx, pdf_processor *proc)
{
	STREAM->clip = 'W';
}

static void op_Wstar(fz_context *ctx, pdf_processor *proc)
{
	STREAM->clip = '*';
}

static void write_clip(fz_context *ctx, pdf_processor *proc, char clip)
{
	if (clip == 'W')
		FILTER.op_W(ctx, proc);
	else if (clip)
		FILTER.op_Wstar(ctx, proc);
}

typedef void paint_fn(fz_context *ctx, pdf_processor *proc);

// How a path is painted: with the operator whole, or in parts once something is cut from it.
typedef struct
{
	paint_fn *whole;
	// NULL if it is not filled.
	paint_fn *fill;
	int strokes;
	int closes;
} painting;

// Writes the path in parts, without what lies in the areas; returns 0, having written nothing, if they cover nothing of it.
static int write_cut_path(fz_context *ctx, pdf_processor *proc, const painting *how, const area *areas, int count)
{
	stream *s = STREAM;
	path_steps parts[3] = { { 0 } };
	int cut[3] = { 0 }, i, any = 0;

	fz_try(ctx)
	{
		if (how->fill)
			any |= cut[CUT_FILL] = cut_path(ctx, &s->path, areas, count, CUT_FILL, &parts[CUT_FILL]);
		if (s->clip)
			any |= cut[CUT_CLIP] = cut_path(ctx, &s->path, areas, count, CUT_CLIP, &parts[CUT_CLIP]);
		if (how->strokes)
			any |= cut[CUT_STROKE] = cut_path(ctx, &s->path, areas, count, CUT_STROKE, &parts[CUT_STROKE]);
		if (any)
		{
			const path_steps *path;
			touch(active);
			if (cut[CUT_FILL] && s->gs->paints[0].is_mesh)
				add_replaced(ctx, active, s->gs->paints[0].gradient);
			if (cut[CUT_STROKE] && s->gs->paints[1].is_mesh)
				add_replaced(ctx, active, s->gs->paints[1].gradient);
			path = cut[CUT_FILL] ? &parts[CUT_FILL] : &s->path;
			// Of a gradient that draws a picture nothing can be cut.
			if (how->fill && path->len && !(cut[CUT_FILL] && s->gs->paints[0].is_mesh))
			{
				write_steps(ctx, path, &FILTER, proc);
				how->fill(ctx, proc);
			}
			path = cut[CUT_STROKE] ? &parts[CUT_STROKE] : &s->path;
			if (how->strokes && path->len && !(cut[CUT_STROKE] && s->gs->paints[1].is_mesh))
			{
				write_steps(ctx, path, &FILTER, proc);
				FILTER.op_S(ctx, proc);
			}
			if (s->clip)
			{
				path = cut[CUT_CLIP] ? &parts[CUT_CLIP] : &s->path;
				write_steps(ctx, path, &FILTER, proc);
				// Nothing is left to show through.
				if (!path->len)
					FILTER.op_re(ctx, proc, 0, 0, 0, 0);
				write_clip(ctx, proc, s->clip);
				FILTER.op_n(ctx, proc);
			}
		}
	}
	fz_always(ctx)
		for (i = 0; i < 3; i++)
			fz_free(ctx, parts[i].steps);
	fz_catch(ctx)
		fz_rethrow(ctx);
	return any;
}

static void paint_path(fz_context *ctx, pdf_processor *proc, painting how)
{
	stream *s = STREAM;
	area *areas = NULL;
	fz_rect box;
	fz_quad quad;
	int count = 0;

	if (how.closes && s->path.len)
		add_step(ctx, &s->path, 'h', 0, 0, 0, 0, 0, 0);
	box = bound_steps(&s->path);
	quad = moved_rect(box, s->gs->ctm);
	fz_var(areas);
	fz_try(ctx)
	{
		if (s->path.len)
		{
			if (how.fill)
				settle_paint(ctx, proc, 0, fz_transform_rect(box, s->gs->ctm));
			if (how.strokes)
				settle_paint(ctx, proc, 1, fz_empty_rect);
			// A line straight across has a box with nothing in it, which a mark meets all the same.
			areas = marks_on(ctx, active, quad, s->gs->ctm, &count);
		}
		if (!count || !write_cut_path(ctx, proc, &how, areas, count))
		{
			write_steps(ctx, &s->path, &FILTER, proc);
			write_clip(ctx, proc, s->clip);
			how.whole(ctx, proc);
		}
	}
	fz_always(ctx)
	{
		fz_free(ctx, areas);
		s->path.len = 0;
		s->clip = 0;
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}

#define PAINTS_PATH(OP, FILL, STROKES, CLOSES, WHOLE) \
	static void OP(fz_context *ctx, pdf_processor *proc) \
	{ \
		paint_path(ctx, proc, (painting) { FILTER.WHOLE, FILL, STROKES, CLOSES }); \
	}

PAINTS_PATH(op_n, NULL, 0, 0, op_n)
PAINTS_PATH(op_S, NULL, 1, 0, op_S)
PAINTS_PATH(op_s, NULL, 1, 1, op_S)
PAINTS_PATH(op_F, FILTER.op_f, 0, 0, op_f)
PAINTS_PATH(op_f, FILTER.op_f, 0, 0, op_f)
PAINTS_PATH(op_fstar, FILTER.op_fstar, 0, 0, op_fstar)
PAINTS_PATH(op_B, FILTER.op_f, 1, 0, op_B)
PAINTS_PATH(op_Bstar, FILTER.op_fstar, 1, 0, op_Bstar)
PAINTS_PATH(op_b, FILTER.op_f, 1, 1, op_B)
PAINTS_PATH(op_bstar, FILTER.op_fstar, 1, 1, op_Bstar)

/* Text */

static void op_Tf(fz_context *ctx, pdf_processor *proc, const char *name, pdf_font_desc *font, float size)
{
	stream *s = STREAM;
	char own_name[24];

	s->gs->font = s->state_font ? s->state_font : pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(Font), name);
	// The filter sets a font of the graphics state again by a name that is none.
	if (s->state_font)
	{
		add_extra(ctx, s, PDF_NAME(Font), s->state_font, own_name, sizeof own_name);
		name = own_name;
	}
	FILTER.op_Tf(ctx, proc, name, font, size);
}

// Where the text will be is not known yet, so a pattern it is painted with counts as shown nowhere else.
static void settle_text(fz_context *ctx, pdf_processor *proc)
{
	settle_paint(ctx, proc, 0, fz_empty_rect);
	settle_paint(ctx, proc, 1, fz_empty_rect);
	active->show++;
	active->letter = 0;
}

static void op_TJ(fz_context *ctx, pdf_processor *proc, pdf_obj *array)
{
	settle_text(ctx, proc);
	FILTER.op_TJ(ctx, proc, array);
}

static void op_Tj(fz_context *ctx, pdf_processor *proc, char *str, size_t len)
{
	settle_text(ctx, proc);
	FILTER.op_Tj(ctx, proc, str, len);
}

static void op_squote(fz_context *ctx, pdf_processor *proc, char *str, size_t len)
{
	settle_text(ctx, proc);
	FILTER.op_squote(ctx, proc, str, len);
}

static void op_dquote(fz_context *ctx, pdf_processor *proc, float aw, float ac, char *str, size_t len)
{
	settle_text(ctx, proc);
	FILTER.op_dquote(ctx, proc, aw, ac, str, len);
}

// Where a letter drawn by content paints, in the space its font is drawn in. MuPDF adds a unit all around what content draws,
// which is more than a whole letter in that space, so it is asked at a larger scale.
static fz_rect bound_drawn_letter(fz_context *ctx, fz_font *font, int gid)
{
	const float scale = 4096;
	fz_rect box = fz_empty_rect;
	fz_device *dev = fz_new_bbox_device(ctx, &box);

	fz_try(ctx)
	{
		fz_run_t3_glyph(ctx, font, gid, fz_scale(scale, scale), dev);
		fz_close_device(ctx, dev);
	}
	fz_always(ctx)
		fz_drop_device(ctx, dev);
	fz_catch(ctx)
		fz_rethrow(ctx);
	return fz_transform_rect(box, fz_scale(1 / scale, 1 / scale));
}

static fz_rect bound_outline(fz_context *ctx, fz_font *font, int gid)
{
	fz_path *path = fz_outline_glyph(ctx, font, gid, fz_identity);
	fz_rect box = fz_empty_rect;

	if (!path)
		return box;
	fz_try(ctx)
		box = fz_bound_path(ctx, path, NULL, fz_identity);
	fz_always(ctx)
		fz_drop_path(ctx, path);
	fz_catch(ctx)
		fz_rethrow(ctx);
	return box;
}

// Where the letter paints, or no box at all if it paints nothing. MuPDF knows only that it is somewhere in the box of its font if
// that has many letters.
static fz_rect bound_letter(fz_context *ctx, const redaction *work, fz_matrix matrix)
{
	fz_font *font = work->font;
	fz_rect box = fz_bound_glyph(ctx, font, work->gid, fz_identity), whole = fz_font_bbox(ctx, font);
	int is_drawn = fz_font_t3_procs(ctx, font) != NULL;

	// Its true box is looked for only where that decides anything.
	if ((is_drawn || !memcmp(&box, &whole, sizeof box)) &&
		(fz_is_infinite_rect(box) || fz_is_empty_rect(box) || is_marked(work, moved_rect(box, matrix))))
		box = is_drawn ? bound_drawn_letter(ctx, font, work->gid) : bound_outline(ctx, font, work->gid);
	return box;
}

static int is_box_marked(const redaction *work, fz_rect box, fz_matrix matrix)
{
	float dx = (box.x1 - box.x0) * EDGE_SHARE, dy = (box.y1 - box.y0) * EDGE_SHARE;

	return is_marked(work, moved_rect(fz_make_rect(box.x0 + dx, box.y0 + dy, box.x1 - dx, box.y1 - dy), matrix));
}

// Whether the letter MuPDF's filter asks about lies under a mark: what it paints, or its place if it paints nothing.
static int is_letter_marked(fz_context *ctx, void *opaque, int *ucsbuf, int ucslen, fz_matrix trm, fz_matrix ctm, fz_rect box,
	int tr, float ca, float CA)
{
	redaction *work = active;
	fz_matrix matrix = fz_concat(trm, ctm);
	int letter = work->letter++;

	if (work->font && work->gid >= 0)
	{
		fz_rect painted = bound_letter(ctx, work, matrix);
		// MuPDF gives a letter that paints nothing a tiny box where it begins.
		if (!fz_is_infinite_rect(painted) && painted.x1 - painted.x0 >= 1e-5f && painted.y1 - painted.y0 >= 1e-5f)
			box = painted;
	}
	if (is_box_marked(work, box, matrix))
	{
		touch(work);
		if (work->gone_len == work->gone_max)
		{
			int max = work->gone_max ? work->gone_max * 2 : 256;
			work->gone = fz_realloc_array(ctx, work->gone, max, gone_letter);
			work->gone_max = max;
		}
		work->gone[work->gone_len++] = (gone_letter) { work->show, letter };
	}
	// It is only left out when the content is written.
	return 0;
}

static int is_letter_gone(fz_context *ctx, void *arg, int cid)
{
	redaction *work = arg;
	const gone_letter *gone = work->gone;
	int letter, at = work->gone_at;

	if (work->looking)
		return 0;
	letter = work->letter++;
	while (at < work->gone_len && (gone[at].show < work->show || (gone[at].show == work->show && gone[at].letter < letter)))
		at++;
	work->gone_at = at;
	if (at == work->gone_len || gone[at].show != work->show || gone[at].letter != letter)
		return 0;
	if (pdf_name_eq(ctx, pdf_dict_get(ctx, STREAM->gs->font, PDF_NAME(Subtype)), PDF_NAME(Type3)))
		add_lost_letter(ctx, work, pdf_to_num(ctx, STREAM->gs->font), cid);
	return 1;
}

/* Pictures and other objects */

static void op_sh(fz_context *ctx, pdf_processor *proc, const char *name, fz_shade *shade)
{
	fz_matrix ctm = STREAM->gs->ctm;

	// What a gradient made of a net of colors shows under a mark cannot be cut out of it, so all of it goes.
	if (is_mesh(shade) && is_marked(active, fz_quad_from_rect(fz_bound_shade(ctx, shade, ctm))))
	{
		add_replaced(ctx, active, pdf_to_num(ctx, pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(Shading), name)));
		touch(active);
	}
	else
		FILTER.op_sh(ctx, proc, name, shade);
}

// Draws the picture without what is marked of it, in place of the one with this name.
static void draw_struck(fz_context *ctx, pdf_processor *proc, pdf_obj *picture, fz_image *image, const area *areas, int count)
{
	fz_matrix ctm = STREAM->gs->ctm;
	pdf_obj *struck = strike_picture(ctx, active->doc, picture, areas, count, hypotf(ctm.a, ctm.b), hypotf(ctm.c, ctm.d));
	char name[24];

	if (!struck)
		return;
	fz_try(ctx)
	{
		add_extra(ctx, STREAM, PDF_NAME(XObject), struck, name, sizeof name);
		FILTER.op_Do_image(ctx, proc, name, image);
	}
	fz_always(ctx)
		pdf_drop_obj(ctx, struck);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

// Draws the picture, as object or in the content itself; returns 0 if no mark lies on it and nothing was done.
static int draw_marked(fz_context *ctx, pdf_processor *proc, pdf_obj *object, fz_image *image)
{
	redaction *work = active;
	fz_quad quad = moved_rect(fz_unit_rect, STREAM->gs->ctm);
	area *areas;
	pdf_obj *own = NULL;
	int i, count;

	if (!is_marked(work, quad))
		return 0;
	touch(work);
	add_replaced(ctx, work, pdf_to_num(ctx, object));
	for (i = 0; i < work->mark_len; i++)
		if (is_all_in(&work->marks[i], &quad))
			return 1;
	if (work->looking)
		return 1;
	areas = marks_on(ctx, work, quad, STREAM->gs->ctm, &count);
	fz_var(own);
	fz_try(ctx)
	{
		if (!object && count)
			object = own = pdf_add_image(ctx, work->doc, image);
		if (count)
			draw_struck(ctx, proc, object, image, areas, count);
	}
	fz_always(ctx)
	{
		pdf_drop_obj(ctx, own);
		fz_free(ctx, areas);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return 1;
}

static void op_BI(fz_context *ctx, pdf_processor *proc, fz_image *image, const char *colorspace)
{
	settle_paint(ctx, proc, 0, fz_transform_rect(fz_unit_rect, STREAM->gs->ctm));
	if (!draw_marked(ctx, proc, NULL, image))
		FILTER.op_BI(ctx, proc, image, colorspace);
}

static void op_Do_image(fz_context *ctx, pdf_processor *proc, const char *name, fz_image *image)
{
	settle_paint(ctx, proc, 0, fz_transform_rect(fz_unit_rect, STREAM->gs->ctm));
	if (!draw_marked(ctx, proc, pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(XObject), name), image))
		FILTER.op_Do_image(ctx, proc, name, image);
}

static void op_Do_form(fz_context *ctx, pdf_processor *proc, const char *name, pdf_obj *form)
{
	// It is drawn with the pattern set here until it sets one of its own.
	settle_text(ctx, proc);
	FILTER.op_Do_form(ctx, proc, name, form);
}

// A graphics state may bring a form that everything after it shows through.
static void op_gs_begin(fz_context *ctx, pdf_processor *proc, const char *name, pdf_obj *extgstate)
{
	stream *s = STREAM;
	pdf_obj *mask = pdf_dict_get(ctx, extgstate, PDF_NAME(SMask));
	pdf_obj *form = pdf_dict_get(ctx, mask, PDF_NAME(G));
	pdf_obj *copy = NULL, *new_mask = NULL, *new_state = NULL;

	s->state_font = pdf_array_get(ctx, pdf_dict_get(ctx, extgstate, PDF_NAME(Font)), 0);
	if (!pdf_is_dict(ctx, form))
	{
		FILTER.op_gs_begin(ctx, proc, name, extgstate);
		return;
	}
	fz_var(copy);
	fz_var(new_mask);
	fz_var(new_state);
	fz_try(ctx)
	{
		char new_name[24];
		copy = __wrap_pdf_filter_xobject_instance(ctx, form, NULL, s->gs->ctm, active->options, NULL);
		if (pdf_objcmp(ctx, copy, form) == 0)
			FILTER.op_gs_begin(ctx, proc, name, extgstate);
		else
		{
			new_mask = pdf_copy_dict(ctx, mask);
			pdf_dict_put(ctx, new_mask, PDF_NAME(G), copy);
			new_state = pdf_copy_dict(ctx, extgstate);
			pdf_dict_put(ctx, new_state, PDF_NAME(SMask), new_mask);
			add_extra(ctx, s, PDF_NAME(ExtGState), new_state, new_name, sizeof new_name);
			FILTER.op_gs_begin(ctx, proc, new_name, new_state);
		}
	}
	fz_always(ctx)
	{
		pdf_drop_obj(ctx, copy);
		pdf_drop_obj(ctx, new_mask);
		pdf_drop_obj(ctx, new_state);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void op_gs_end(fz_context *ctx, pdf_processor *proc)
{
	STREAM->state_font = NULL;
	FILTER.op_gs_end(ctx, proc);
}

/* Streams */

static void drop_stream(fz_context *ctx, stream *s)
{
	while (s->gs)
		pop_graphics(ctx, s);
	fz_free(ctx, s->path.steps);
	pdf_drop_obj(ctx, s->extra);
	fz_free(ctx, s);
}

static void end_stream(fz_context *ctx, pdf_processor *proc)
{
	stream *s = STREAM;
	void (*drop)(fz_context *, pdf_processor *) = s->filter.drop_processor;

	active->top = s->next;
	active->open_len = s->floor;
	drop(ctx, proc);
	drop_stream(ctx, s);
}

// Adds resources where the filter looks up names it does not find among the content's own.
static void add_frame(fz_context *ctx, pdf_resource_stack ***end, pdf_obj *resources)
{
	pdf_resource_stack *frame = fz_malloc_struct(ctx, pdf_resource_stack);

	frame->resources = pdf_keep_obj(ctx, resources);
	**end = frame;
	*end = &frame->next;
}

static pdf_processor *new_redacting_filter(fz_context *ctx, pdf_document *doc, pdf_processor *chain, int struct_parents,
	fz_matrix transform, pdf_filter_options *options, void *sanitize)
{
	stream *s = fz_malloc_struct(ctx, stream);
	pdf_processor *proc = NULL;
	pdf_resource_stack **end;
	const pdf_resource_stack *outer;

	fz_var(proc);
	fz_try(ctx)
	{
		s->base = transform;
		s->floor = active->open_len;
		push_graphics(ctx, s);
		s->extra = pdf_new_dict(ctx, doc, 2);
		if (struct_parents >= 0)
			s->descriptions = pdf_lookup_number(ctx, pdf_dict_getp(ctx, pdf_trailer(ctx, doc), "Root/StructTreeRoot/ParentTree"), struct_parents);
		proc = pdf_new_sanitize_filter(ctx, doc, chain, struct_parents, transform, options, sanitize);
		leave_out_letters(ctx, doc, proc, !active->is_tile, is_letter_gone, active);
		active->is_tile = 0;
		end = &proc->rstack;
		add_frame(ctx, &end, s->extra);
		// Readers ask the content that draws a form for what the form does not have.
		for (outer = active->top ? active->top->proc->rstack : NULL; outer; outer = outer->next)
			add_frame(ctx, &end, outer->resources);
	}
	fz_catch(ctx)
	{
		if (proc)
			proc->closed = 1;
		pdf_drop_processor(ctx, proc);
		drop_stream(ctx, s);
		fz_rethrow(ctx);
	}

	s->proc = proc;
	s->filter = *proc;
	s->next = active->top;
	active->top = s;

	proc->usage = "View";
	proc->drop_processor = end_stream;
	proc->op_q = op_q;
	proc->op_Q = op_Q;
	proc->op_cm = op_cm;
	proc->op_gs_begin = op_gs_begin;
	proc->op_gs_end = op_gs_end;
	proc->op_BMC = op_BMC;
	proc->op_BDC = op_BDC;
	proc->op_EMC = op_EMC;
	proc->op_DP = op_DP;
	proc->op_SC_pattern = op_SC_pattern;
	proc->op_sc_pattern = op_sc_pattern;
	proc->op_SC_shade = op_SC_shade;
	proc->op_sc_shade = op_sc_shade;
	proc->op_CS = op_CS;
	proc->op_cs = op_cs;
	proc->op_SC_color = op_SC_color;
	proc->op_sc_color = op_sc_color;
	proc->op_G = op_G;
	proc->op_g = op_g;
	proc->op_RG = op_RG;
	proc->op_rg = op_rg;
	proc->op_K = op_K;
	proc->op_k = op_k;
	proc->op_m = op_m;
	proc->op_l = op_l;
	proc->op_c = op_c;
	proc->op_v = op_v;
	proc->op_y = op_y;
	proc->op_h = op_h;
	proc->op_re = op_re;
	proc->op_W = op_W;
	proc->op_Wstar = op_Wstar;
	proc->op_n = op_n;
	proc->op_S = op_S;
	proc->op_s = op_s;
	proc->op_F = op_F;
	proc->op_f = op_f;
	proc->op_fstar = op_fstar;
	proc->op_B = op_B;
	proc->op_Bstar = op_Bstar;
	proc->op_b = op_b;
	proc->op_bstar = op_bstar;
	proc->op_Tf = op_Tf;
	proc->op_TJ = op_TJ;
	proc->op_Tj = op_Tj;
	proc->op_squote = op_squote;
	proc->op_dquote = op_dquote;
	proc->op_sh = op_sh;
	proc->op_BI = op_BI;
	proc->op_Do_image = op_Do_image;
	proc->op_Do_form = op_Do_form;
	return proc;
}

// Paints the marks after everything else the page draws.
static void paint_marks(fz_context *ctx, fz_buffer *content, void *opaque)
{
	redaction *work = opaque;
	int i, j;

	fz_append_string(ctx, content, "\nq\n");
	for (i = 0; i < work->mark_len; i++)
	{
		const fz_point *corners = work->marks[i].corners;
		int color = work->colors[i];
		fz_append_printf(ctx, content, "%g %g %g rg\n", (color >> 16 & 255) / 255.0f, (color >> 8 & 255) / 255.0f, (color & 255) / 255.0f);
		for (j = 0; j < 4; j++)
			fz_append_printf(ctx, content, "%g %g %c\n", corners[j].x, corners[j].y, j ? 'l' : 'm');
		fz_append_string(ctx, content, "h f\n");
	}
	fz_append_string(ctx, content, "Q\n");
}

// Goes through the page's content, or what the annotation draws if there is one, only to look or to write it again.
static void go_through(fz_context *ctx, redaction *work, pdf_page *page, pdf_annot *annot, int looking)
{
	pdf_sanitize_filter_options sanitize = { NULL, NULL, looking ? is_letter_marked : NULL, NULL, NULL };
	pdf_filter_factory filters[2] = { { new_redacting_filter, &sanitize }, { NULL, NULL } };
	pdf_filter_options options = { 0 };
	pdf_obj *look, *copy = NULL;

	options.instance_forms = 1;
	options.no_update = looking;
	options.filters = filters;
	options.opaque = work;
	if (!looking)
		options.complete = paint_marks;
	if (looking && work->pieces)
		memset(work->pieces, 0, work->piece_max);
	if (looking)
		work->gone_len = 0;
	work->gone_at = 0;
	work->show = 0;
	work->looking = looking;
	work->options = &options;
	work->piece_len = 0;
	work->open_len = 0;
	work->depth = 0;
	work->copies = 0;

	fz_var(copy);
	active = work;
	show_all_layers(1);
	fz_try(ctx)
	{
		if (annot)
		{
			look = pdf_annot_ap(ctx, annot);
			copy = __wrap_pdf_filter_xobject_instance(ctx, look, NULL, pdf_annot_transform(ctx, annot), &options, NULL);
		}
		else
			pdf_filter_page_contents(ctx, work->doc, page, &options);
	}
	fz_always(ctx)
	{
		show_all_layers(0);
		active = NULL;
		work->options = NULL;
		pdf_drop_obj(ctx, copy);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void set_marks(redaction *work, const area *marks, int count)
{
	work->marks = marks;
	work->mark_len = count;
	bound_marks(work);
	work->touched = 0;
}

void redact_page(fz_context *ctx, redaction *work, pdf_page *page, const area *marks, const int *colors, int count)
{
	pdf_obj *resources = pdf_keep_obj(ctx, pdf_page_resources(ctx, page));

	set_marks(work, marks, count);
	work->colors = colors;
	fz_try(ctx)
	{
		go_through(ctx, work, page, NULL, 1);
		go_through(ctx, work, page, NULL, 0);
		if (pdf_objcmp(ctx, resources, pdf_page_resources(ctx, page)))
			keep_resources(ctx, pdf_page_resources(ctx, page), resources);
	}
	fz_always(ctx)
		pdf_drop_obj(ctx, resources);
	fz_catch(ctx)
		fz_rethrow(ctx);
	// A small picture of the page as it was, and what apps kept of it for themselves.
	forget(ctx, page->obj, "Thumb");
	forget(ctx, page->obj, "PieceInfo");
	forget(ctx, page->obj, "Metadata");
}

// Whether what an annotation of this kind draws is only a part of the rectangle around it.
static int is_drawn_thin(fz_context *ctx, pdf_obj *subtype)
{
	return pdf_name_eq(ctx, subtype, PDF_NAME(Ink)) || pdf_name_eq(ctx, subtype, PDF_NAME(Line)) ||
		pdf_name_eq(ctx, subtype, PDF_NAME(Polygon)) || pdf_name_eq(ctx, subtype, PDF_NAME(PolyLine)) ||
		pdf_name_eq(ctx, subtype, PDF_NAME(Square)) || pdf_name_eq(ctx, subtype, PDF_NAME(Circle));
}

int is_annotation_marked(fz_context *ctx, redaction *work, pdf_page *page, pdf_obj *annotation, const area *marks, int count)
{
	pdf_obj *quads = pdf_dict_get(ctx, annotation, PDF_NAME(QuadPoints));
	fz_rect box = pdf_dict_get_rect(ctx, annotation, PDF_NAME(Rect));
	pdf_annot *annot;
	int i, n = pdf_array_len(ctx, quads) / 8;

	set_marks(work, marks, count);
	for (i = 0; i < n; i++)
	{
		fz_point points[4];
		area made;
		int j;
		for (j = 0; j < 4; j++)
			points[j] = fz_make_point(pdf_array_get_real(ctx, quads, 8 * i + 2 * j), pdf_array_get_real(ctx, quads, 8 * i + 2 * j + 1));
		if (make_area(&made, points) &&
			is_marked(work, fz_make_quad(made.corners[0].x, made.corners[0].y, made.corners[1].x, made.corners[1].y,
				made.corners[3].x, made.corners[3].y, made.corners[2].x, made.corners[2].y)))
			return 1;
	}
	if (n > 0 || !is_marked(work, fz_quad_from_rect(box)))
		return 0;
	if (!is_drawn_thin(ctx, pdf_dict_get(ctx, annotation, PDF_NAME(Subtype))))
		return 1;
	for (annot = pdf_first_annot(ctx, page); annot; annot = pdf_next_annot(ctx, annot))
		if (pdf_objcmp(ctx, pdf_annot_obj(ctx, annot), annotation) == 0 && pdf_annot_ap(ctx, annot))
		{
			go_through(ctx, work, page, annot, 1);
			return work->touched;
		}
	return 1;
}
