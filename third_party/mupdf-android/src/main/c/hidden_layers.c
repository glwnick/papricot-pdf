// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Takes what lies on hidden layers out of a page (docs/adr/0075-removing-hidden-data.md).
//
// MuPDF writes a page's content again without part of it for redactions, through a filter that keeps the place of the
// text after what it leaves out, and only the resources still used. Here the same filter leaves out what MuPDF does not draw
// because its layer is hidden, wherever that is: on the page, in forms and patterns drawn on it, and in the looks of its
// annotations.
//
// The binding has no function for this, so the app calls the one for redactions, PDFPage.applyRedactions, with HIDDEN_LAYERS
// as its image method, which is none of MuPDF's; its line art then says what to do, and its text on what. The linker
// sends that call, and every question whether a layer is hidden, here (--wrap in build.gradle.kts), so MuPDF stays unmodified.

#include "compressing.h"

#define HIDDEN_LAYERS (-2)

enum
{
	// Whether the layer at the place opts->text of the document's list is hidden.
	IS_LAYER_HIDDEN = 0,
	// Whether the annotation at the place opts->text of the page's list is on a hidden layer.
	IS_ANNOTATION_HIDDEN = 1,
	// Whether anything on the page is on a hidden layer, or a resource it lists.
	HAS_HIDDEN = 2,
	// Takes it out, inside an operation of the caller's.
	REMOVE_HIDDEN = 3,
};

// How the app shows documents: MuPDF asks whether a layer is hidden for this.
#define USAGE "View"

// How far up a document's structure descriptions are looked for.
#define MAX_STRUCTURE_DEPTH 32

// A step of a path: the operator that adds it, and its numbers.
struct path_step
{
	char op;
	float n[6];
};

// The filter at work on one stream of content after the other.
typedef struct
{
	pdf_document *doc;
	pdf_processor *proc;
	// The functions of MuPDF's filter, which those below stand before.
	pdf_processor filter;
	// What describes the pieces of content being read, the innermost last, NULL for one nothing does.
	pdf_obj *descriptions;
	pdf_obj **open;
	int len, max;
	// The hidden path being built, which is written only if it clips what follows.
	struct path_step *path;
	int path_len, path_max;
	int clips;
	int removing;
	int found;
} layer_filter;

static _Thread_local layer_filter *active;

// While a document is compressed, what lies on hidden layers counts as well (compressing.h).
static _Thread_local int all_layers_shown;

void show_all_layers(int shown)
{
	all_layers_shown = shown;
}

// The names --wrap gives the functions and their replacements.
int __real_pdf_redact_page(fz_context *ctx, pdf_document *doc, pdf_page *page, pdf_redact_options *opts);
int __wrap_pdf_redact_page(fz_context *ctx, pdf_document *doc, pdf_page *page, pdf_redact_options *opts);
int __real_pdf_is_ocg_hidden(fz_context *ctx, pdf_document *doc, pdf_resource_stack *rdb, const char *usage, pdf_obj *ocg);
int __wrap_pdf_is_ocg_hidden(fz_context *ctx, pdf_document *doc, pdf_resource_stack *rdb, const char *usage, pdf_obj *ocg);

static void forget(fz_context *ctx, pdf_obj *dict, const char *key)
{
	if (pdf_dict_gets(ctx, dict, key))
		pdf_dict_dels(ctx, dict, key);
}

// Takes out what the structure element says in place of what is hidden, and those around it that hold nothing else.
static void forget_description(fz_context *ctx, pdf_obj *element)
{
	int depth;

	for (depth = 0; depth < MAX_STRUCTURE_DEPTH && pdf_is_dict(ctx, element); depth++)
	{
		if (depth > 0 && pdf_array_len(ctx, pdf_dict_get(ctx, element, PDF_NAME(K))) > 1)
			return;
		if (pdf_name_eq(ctx, pdf_dict_get(ctx, element, PDF_NAME(Type)), PDF_NAME(StructTreeRoot)))
			return;
		forget(ctx, element, "Alt");
		forget(ctx, element, "ActualText");
		forget(ctx, element, "E");
		forget(ctx, element, "T");
		element = pdf_dict_get(ctx, element, PDF_NAME(P));
	}
}

static void forget_open_descriptions(fz_context *ctx, layer_filter *f)
{
	int i;

	if (!f->removing)
		return;
	for (i = 0; i < f->len; i++)
		if (f->open[i])
			forget_description(ctx, f->open[i]);
}

int __wrap_pdf_is_ocg_hidden(fz_context *ctx, pdf_document *doc, pdf_resource_stack *rdb, const char *usage, pdf_obj *ocg)
{
	int hidden = !all_layers_shown && __real_pdf_is_ocg_hidden(ctx, doc, rdb, usage, ocg);

	if (hidden && active && active->doc == doc)
	{
		active->found = 1;
		forget_open_descriptions(ctx, active);
	}
	return hidden;
}

static void begin_content(fz_context *ctx, layer_filter *f, pdf_obj *properties)
{
	pdf_obj *mcid = pdf_dict_get(ctx, properties, PDF_NAME(MCID));
	pdf_obj *element = pdf_is_int(ctx, mcid) ? pdf_array_get(ctx, f->descriptions, pdf_to_int(ctx, mcid)) : NULL;

	if (f->len == f->max)
	{
		int max = f->max ? f->max * 2 : 32;
		f->open = fz_realloc_array(ctx, f->open, max, pdf_obj *);
		f->max = max;
	}
	f->open[f->len++] = element;
	if (f->proc->hidden && f->removing && element)
		forget_description(ctx, element);
}

// What marks hidden content goes with it, as the marks would still ask for its layer.
static void op_BMC(fz_context *ctx, pdf_processor *proc, const char *tag)
{
	if (!proc->hidden)
		active->filter.op_BMC(ctx, proc, tag);
	begin_content(ctx, active, NULL);
}

static void op_BDC(fz_context *ctx, pdf_processor *proc, const char *tag, pdf_obj *raw, pdf_obj *cooked)
{
	// MuPDF asks for the layer, and counts what is hidden, only after this.
	int hides = proc->hidden || (!strcmp(tag, "OC") && pdf_is_ocg_hidden(ctx, active->doc, proc->rstack, proc->usage, raw));

	if (!hides)
		active->filter.op_BDC(ctx, proc, tag, raw, cooked);
	begin_content(ctx, active, cooked);
}

static void op_EMC(fz_context *ctx, pdf_processor *proc)
{
	if (!proc->hidden)
		active->filter.op_EMC(ctx, proc);
	if (active->len > 0)
		active->len--;
}

static void add_step(fz_context *ctx, layer_filter *f, char op, float a, float b, float c, float d, float e, float g)
{
	if (f->path_len == f->path_max)
	{
		int max = f->path_max ? f->path_max * 2 : 32;
		f->path = fz_realloc_array(ctx, f->path, max, struct path_step);
		f->path_max = max;
	}
	f->path[f->path_len++] = (struct path_step) { op, { a, b, c, d, e, g } };
}

static void op_m(fz_context *ctx, pdf_processor *proc, float x, float y)
{
	if (proc->hidden)
		add_step(ctx, active, 'm', x, y, 0, 0, 0, 0);
	else
		active->filter.op_m(ctx, proc, x, y);
}

static void op_l(fz_context *ctx, pdf_processor *proc, float x, float y)
{
	if (proc->hidden)
		add_step(ctx, active, 'l', x, y, 0, 0, 0, 0);
	else
		active->filter.op_l(ctx, proc, x, y);
}

static void op_c(fz_context *ctx, pdf_processor *proc, float x1, float y1, float x2, float y2, float x3, float y3)
{
	if (proc->hidden)
		add_step(ctx, active, 'c', x1, y1, x2, y2, x3, y3);
	else
		active->filter.op_c(ctx, proc, x1, y1, x2, y2, x3, y3);
}

static void op_v(fz_context *ctx, pdf_processor *proc, float x2, float y2, float x3, float y3)
{
	if (proc->hidden)
		add_step(ctx, active, 'v', x2, y2, x3, y3, 0, 0);
	else
		active->filter.op_v(ctx, proc, x2, y2, x3, y3);
}

static void op_y(fz_context *ctx, pdf_processor *proc, float x1, float y1, float x3, float y3)
{
	if (proc->hidden)
		add_step(ctx, active, 'y', x1, y1, x3, y3, 0, 0);
	else
		active->filter.op_y(ctx, proc, x1, y1, x3, y3);
}

static void op_h(fz_context *ctx, pdf_processor *proc)
{
	if (proc->hidden)
		add_step(ctx, active, 'h', 0, 0, 0, 0, 0, 0);
	else
		active->filter.op_h(ctx, proc);
}

static void op_re(fz_context *ctx, pdf_processor *proc, float x, float y, float w, float h)
{
	if (proc->hidden)
		add_step(ctx, active, 'r', x, y, w, h, 0, 0);
	else
		active->filter.op_re(ctx, proc, x, y, w, h);
}

static void op_W(fz_context *ctx, pdf_processor *proc)
{
	if (proc->hidden)
	{
		active->clips = 1;
		add_step(ctx, active, 'W', 0, 0, 0, 0, 0, 0);
	}
	else
		active->filter.op_W(ctx, proc);
}

static void op_Wstar(fz_context *ctx, pdf_processor *proc)
{
	if (proc->hidden)
	{
		active->clips = 1;
		add_step(ctx, active, '*', 0, 0, 0, 0, 0, 0);
	}
	else
		active->filter.op_Wstar(ctx, proc);
}

// Ends a hidden path. One that clips is still written, as it goes for what is shown after it too, but is not painted.
static void end_hidden_path(fz_context *ctx, pdf_processor *proc)
{
	layer_filter *f = active;
	int i;

	for (i = 0; f->clips && i < f->path_len; i++)
	{
		const float *n = f->path[i].n;
		switch (f->path[i].op)
		{
		case 'm': f->filter.op_m(ctx, proc, n[0], n[1]); break;
		case 'l': f->filter.op_l(ctx, proc, n[0], n[1]); break;
		case 'c': f->filter.op_c(ctx, proc, n[0], n[1], n[2], n[3], n[4], n[5]); break;
		case 'v': f->filter.op_v(ctx, proc, n[0], n[1], n[2], n[3]); break;
		case 'y': f->filter.op_y(ctx, proc, n[0], n[1], n[2], n[3]); break;
		case 'h': f->filter.op_h(ctx, proc); break;
		case 'r': f->filter.op_re(ctx, proc, n[0], n[1], n[2], n[3]); break;
		case 'W': f->filter.op_W(ctx, proc); break;
		case '*': f->filter.op_Wstar(ctx, proc); break;
		}
	}
	if (f->clips)
		f->filter.op_n(ctx, proc);
	f->path_len = 0;
	f->clips = 0;
}

#define PAINTS_PATH(OP) \
	static void OP(fz_context *ctx, pdf_processor *proc) \
	{ \
		if (proc->hidden) \
			end_hidden_path(ctx, proc); \
		else \
			active->filter.OP(ctx, proc); \
	}

PAINTS_PATH(op_n)
PAINTS_PATH(op_S)
PAINTS_PATH(op_s)
PAINTS_PATH(op_F)
PAINTS_PATH(op_f)
PAINTS_PATH(op_fstar)
PAINTS_PATH(op_B)
PAINTS_PATH(op_Bstar)
PAINTS_PATH(op_b)
PAINTS_PATH(op_bstar)

static void op_BI(fz_context *ctx, pdf_processor *proc, fz_image *image, const char *colorspace)
{
	if (!proc->hidden)
		active->filter.op_BI(ctx, proc, image, colorspace);
}

static void op_sh(fz_context *ctx, pdf_processor *proc, const char *name, fz_shade *shade)
{
	if (!proc->hidden)
		active->filter.op_sh(ctx, proc, name, shade);
}

static void op_Do_image(fz_context *ctx, pdf_processor *proc, const char *name, fz_image *image)
{
	if (!proc->hidden)
		active->filter.op_Do_image(ctx, proc, name, image);
}

static void op_Do_form(fz_context *ctx, pdf_processor *proc, const char *name, pdf_obj *form)
{
	if (!proc->hidden)
		active->filter.op_Do_form(ctx, proc, name, form);
}

// Marks a place or says something about it, which may be hidden text's own words.
static void op_DP(fz_context *ctx, pdf_processor *proc, const char *tag, pdf_obj *raw, pdf_obj *cooked)
{
	if (!proc->hidden)
		active->filter.op_DP(ctx, proc, tag, raw, cooked);
}

static int is_text_hidden(fz_context *ctx, void *opaque, int *ucsbuf, int ucslen, fz_matrix trm, fz_matrix ctm, fz_rect bbox,
	int tr, float ca, float CA)
{
	return active->proc->hidden > 0;
}

// Asks about the drawings the content lists too, whether or not it draws them: the ones it does not are left out as well.
static void push_resources(fz_context *ctx, pdf_processor *proc, pdf_obj *res)
{
	pdf_obj *drawings = pdf_dict_get(ctx, res, PDF_NAME(XObject));
	int i, n = pdf_dict_len(ctx, drawings);

	active->filter.push_resources(ctx, proc, res);
	for (i = 0; i < n; i++)
	{
		pdf_obj *layer = pdf_dict_get(ctx, pdf_dict_get_val(ctx, drawings, i), PDF_NAME(OC));
		if (layer)
			(void) pdf_is_ocg_hidden(ctx, active->doc, proc->rstack, USAGE, layer);
	}
}

static pdf_processor *new_layer_filter(fz_context *ctx, pdf_document *doc, pdf_processor *chain, int struct_parents,
	fz_matrix transform, pdf_filter_options *options, void *sanitize)
{
	pdf_processor *proc = pdf_new_sanitize_filter(ctx, doc, chain, struct_parents, transform, options, sanitize);
	layer_filter *f = active;

	f->proc = proc;
	f->filter = *proc;
	f->len = 0;
	f->path_len = 0;
	f->clips = 0;
	f->descriptions = struct_parents < 0 ? NULL :
		pdf_lookup_number(ctx, pdf_dict_getp(ctx, pdf_trailer(ctx, doc), "Root/StructTreeRoot/ParentTree"), struct_parents);

	proc->usage = USAGE;
	proc->push_resources = push_resources;
	proc->op_BMC = op_BMC;
	proc->op_BDC = op_BDC;
	proc->op_EMC = op_EMC;
	proc->op_DP = op_DP;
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
	proc->op_BI = op_BI;
	proc->op_sh = op_sh;
	proc->op_Do_image = op_Do_image;
	proc->op_Do_form = op_Do_form;
	return proc;
}

// Goes through the content of the page, or of the annotation if there is one; returns whether anything in it is hidden.
static int filter_content(fz_context *ctx, pdf_page *page, pdf_annot *annot, int removing)
{
	pdf_sanitize_filter_options sanitize = { NULL, NULL, is_text_hidden, NULL, NULL };
	pdf_filter_factory filters[2] = { { new_layer_filter, &sanitize }, { NULL, NULL } };
	pdf_filter_options options = { 0 };
	layer_filter state = { 0 };

	options.recurse = 1;
	options.no_update = !removing;
	options.filters = filters;
	state.doc = page->doc;
	state.removing = removing;

	active = &state;
	fz_try(ctx)
	{
		if (annot)
			pdf_filter_annot_contents(ctx, page->doc, annot, &options);
		else
			pdf_filter_page_contents(ctx, page->doc, page, &options);
	}
	fz_always(ctx)
	{
		active = NULL;
		fz_free(ctx, state.open);
		fz_free(ctx, state.path);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return state.found;
}

// An annotation's look is written again only if something in it is hidden.
static int filter_annotation(fz_context *ctx, pdf_page *page, pdf_annot *annot, int removing)
{
	int found = filter_content(ctx, page, annot, 0);

	if (found && removing)
		(void) filter_content(ctx, page, annot, 1);
	return found;
}

static int filter_page(fz_context *ctx, pdf_page *page, int removing)
{
	int found = filter_content(ctx, page, NULL, removing);
	pdf_annot *annot;

	for (annot = pdf_first_annot(ctx, page); annot; annot = pdf_next_annot(ctx, annot))
		found |= filter_annotation(ctx, page, annot, removing);
	for (annot = pdf_first_widget(ctx, page); annot; annot = pdf_next_widget(ctx, annot))
		found |= filter_annotation(ctx, page, annot, removing);
	return found;
}

int __wrap_pdf_redact_page(fz_context *ctx, pdf_document *doc, pdf_page *page, pdf_redact_options *opts)
{
	pdf_obj *layer, *annot;

	if (!opts || opts->image_method != HIDDEN_LAYERS)
		return __real_pdf_redact_page(ctx, doc, page, opts);

	switch (opts->line_art)
	{
	case IS_LAYER_HIDDEN:
		layer = pdf_array_get(ctx, pdf_dict_getp(ctx, pdf_trailer(ctx, doc), "Root/OCProperties/OCGs"), opts->text);
		return pdf_is_ocg_hidden(ctx, doc, NULL, USAGE, layer);
	case IS_ANNOTATION_HIDDEN:
		annot = pdf_array_get(ctx, pdf_dict_get(ctx, page->obj, PDF_NAME(Annots)), opts->text);
		return pdf_is_ocg_hidden(ctx, doc, NULL, USAGE, pdf_dict_get(ctx, annot, PDF_NAME(OC)));
	default:
		return filter_page(ctx, page, opts->line_art == REMOVE_HIDDEN);
	}
}
