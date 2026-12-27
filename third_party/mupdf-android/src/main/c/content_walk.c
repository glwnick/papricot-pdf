// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Finds out what a document's content uses, and leaves only the letters used in its fonts (docs/adr/0076-compressing.md).
//
// MuPDF has pdf_subset_fonts for that, which is not used, as documents would change: it misses letters in patterns, soft
// masks, Type 3 fonts and looks of annotations that are not shown now, and cuts the widths of letters to whole numbers. This
// walk goes to all of those, hidden layers too. The cutting itself is MuPDF's, and a font takes the place of the one it was
// made of only once every letter used has the same number, outline and width in both.

#include "compressing.h"

#include <math.h>
#include <string.h>

#define MAX_CODE 65535
#define SET_BYTES ((MAX_CODE + 1) / 8)

// How deep forms may lie in each other, and how often one is gone through again because it is shown larger.
#define MAX_DEPTH 64
#define MAX_VISITS 8
// How many forms are gone through in all: only a document made to keep readers busy has more.
#define MAX_FORMS 1000000

typedef struct
{
	pdf_obj *stream;
	// Its key in a font's descriptor.
	pdf_obj *key;
	int truetype;
	int cid;
	int symbolic;
	// It stays as it is.
	int keep;
	unsigned char *gids;
} font_file;

// A font of the document; several can share a file.
typedef struct
{
	pdf_obj *dict;
	pdf_font_desc *desc;
	// The place of its file, or -1 if nothing is to be cut from it.
	int file;
	unsigned char *cids;
} font_face;

typedef struct state state;
struct state
{
	state *next;
	fz_matrix ctm;
	// Whether ctm says how large something is shown.
	int placed;
	// The place of the font, or -1.
	int face;
	// The letters shown of a Type 3 font, or NULL.
	unsigned char *letters;
};

typedef struct
{
	int num;
	int face;
} form_key;

typedef struct
{
	float scale;
	int visits;
} form_visit;

typedef struct
{
	float width, height;
} picture_size;

struct content_walk
{
	pdf_document *doc;
	font_file *files;
	int file_len, file_max;
	font_face *faces;
	int face_len, face_max;
	// The place of a font by its number, one more than it is.
	fz_hash_table *face_of;
	fz_hash_table *file_of;
	// How each form and pattern was gone through, by its number and the font it began with.
	fz_hash_table *visits;
	// The numbers of all of these, and of the Type 3 fonts and gradients.
	fz_hash_table *seen;
	fz_hash_table *pictures;
	// The letters shown of each Type 3 font, by its number.
	fz_hash_table *letters;
	int forms;
	// Part of the content could not be read, so nobody knows all it uses.
	int unsure;
};

typedef struct
{
	pdf_processor super;
	content_walk *walk;
	state *gs;
	// Where Q stops: the state the content being read began with.
	state *floor;
	// The font of the graphics state dictionary being read.
	pdf_obj *state_font;
	int depth;
} walker;

static void drop_visit(fz_context *ctx, void *visit)
{
	fz_free(ctx, visit);
}

content_walk *new_content_walk(fz_context *ctx, pdf_document *doc)
{
	content_walk *walk = fz_malloc_struct(ctx, content_walk);

	fz_try(ctx)
	{
		walk->doc = pdf_keep_document(ctx, doc);
		walk->face_of = fz_new_hash_table(ctx, 64, sizeof(int), -1, NULL);
		walk->file_of = fz_new_hash_table(ctx, 64, sizeof(int), -1, NULL);
		walk->visits = fz_new_hash_table(ctx, 256, sizeof(form_key), -1, drop_visit);
		walk->seen = fz_new_hash_table(ctx, 256, sizeof(int), -1, NULL);
		walk->pictures = fz_new_hash_table(ctx, 256, sizeof(int), -1, drop_visit);
		walk->letters = fz_new_hash_table(ctx, 16, sizeof(int), -1, drop_visit);
	}
	fz_catch(ctx)
	{
		drop_content_walk(ctx, walk);
		fz_rethrow(ctx);
	}
	return walk;
}

void drop_content_walk(fz_context *ctx, content_walk *walk)
{
	int i;

	if (!walk)
		return;
	for (i = 0; i < walk->file_len; i++)
	{
		pdf_drop_obj(ctx, walk->files[i].stream);
		fz_free(ctx, walk->files[i].gids);
	}
	for (i = 0; i < walk->face_len; i++)
	{
		pdf_drop_obj(ctx, walk->faces[i].dict);
		pdf_drop_font(ctx, walk->faces[i].desc);
		fz_free(ctx, walk->faces[i].cids);
	}
	fz_free(ctx, walk->files);
	fz_free(ctx, walk->faces);
	fz_drop_hash_table(ctx, walk->face_of);
	fz_drop_hash_table(ctx, walk->file_of);
	fz_drop_hash_table(ctx, walk->visits);
	fz_drop_hash_table(ctx, walk->seen);
	fz_drop_hash_table(ctx, walk->pictures);
	fz_drop_hash_table(ctx, walk->letters);
	pdf_drop_document(ctx, walk->doc);
	fz_free(ctx, walk);
}

static void add_to(unsigned char *set, int code)
{
	set[code >> 3] |= 1 << (code & 7);
}

static int is_in(const unsigned char *set, int code)
{
	return set[code >> 3] >> (code & 7) & 1;
}

// The dictionary that has the descriptor of font: a composite one's only descendant.
static pdf_obj *described_font(fz_context *ctx, pdf_obj *font)
{
	if (pdf_name_eq(ctx, pdf_dict_get(ctx, font, PDF_NAME(Subtype)), PDF_NAME(Type0)))
		return pdf_array_get(ctx, pdf_dict_get(ctx, font, PDF_NAME(DescendantFonts)), 0);
	return font;
}

// Whether name says that the font was cut before: six letters and a plus sign.
static int is_cut_name(const char *name)
{
	int i;

	for (i = 0; i < 6; i++)
		if (name[i] < 'A' || name[i] > 'Z')
			return 0;
	return name[6] == '+';
}

static int is_symbolic(fz_context *ctx, pdf_obj *descriptor)
{
	int flags = pdf_dict_get_int(ctx, descriptor, PDF_NAME(Flags));

	return (flags & PDF_FD_SYMBOLIC) != 0 || (flags & PDF_FD_NONSYMBOLIC) == 0;
}

// The file of the font, if it is one letters can be cut from, else NULL.
static pdf_obj *cuttable_file(fz_context *ctx, pdf_obj *font, pdf_obj **key, int *truetype, int *cid)
{
	pdf_obj *described = described_font(ctx, font);
	pdf_obj *subtype = pdf_dict_get(ctx, described, PDF_NAME(Subtype));
	pdf_obj *descriptor = pdf_dict_get(ctx, described, PDF_NAME(FontDescriptor));
	pdf_obj *file, *format;

	*cid = described != font;
	*truetype = 1;
	*key = PDF_NAME(FontFile2);
	if (is_cut_name(pdf_dict_get_name(ctx, descriptor, PDF_NAME(FontName))))
		return NULL;
	// Lists of what the font has, which would no longer be true.
	if (pdf_dict_gets(ctx, descriptor, "CIDSet") || pdf_dict_gets(ctx, descriptor, "CharSet"))
		return NULL;
	// Without it readers ask the font itself what its letters are, which a cut one no longer says.
	if (*cid && !pdf_dict_get(ctx, font, PDF_NAME(ToUnicode)))
		return NULL;
	if (pdf_name_eq(ctx, subtype, PDF_NAME(CIDFontType0)))
	{
		*key = PDF_NAME(FontFile3);
		file = pdf_dict_get(ctx, descriptor, *key);
		format = pdf_dict_get(ctx, file, PDF_NAME(Subtype));
		*truetype = pdf_name_eq(ctx, format, PDF_NAME(OpenType));
		if (!*truetype && !pdf_name_eq(ctx, format, PDF_NAME(CIDFontType0C)))
			return NULL;
	}
	else if (pdf_name_eq(ctx, subtype, *cid ? PDF_NAME(CIDFontType2) : PDF_NAME(TrueType)))
		file = pdf_dict_get(ctx, descriptor, *key);
	else
		return NULL;
	return pdf_is_indirect(ctx, file) && pdf_is_stream(ctx, file) ? file : NULL;
}

// The place of the file of font, or -1.
static int find_file(fz_context *ctx, content_walk *walk, pdf_obj *font)
{
	pdf_obj *key;
	int truetype, cid, num, symbolic;
	intptr_t place;
	pdf_obj *stream = cuttable_file(ctx, font, &key, &truetype, &cid);
	font_file *file;

	if (!stream)
	{
		// Another font may still have the same file.
		pdf_obj *descriptor = pdf_dict_get(ctx, described_font(ctx, font), PDF_NAME(FontDescriptor));
		num = pdf_to_num(ctx, pdf_dict_get(ctx, descriptor, PDF_NAME(FontFile2)));
		if (!num)
			num = pdf_to_num(ctx, pdf_dict_get(ctx, descriptor, PDF_NAME(FontFile3)));
		if (!num)
			return -1;
		stream = pdf_dict_get(ctx, descriptor, PDF_NAME(FontFile2));
		if (!stream)
			stream = pdf_dict_get(ctx, descriptor, PDF_NAME(FontFile3));
		key = NULL;
	}
	num = pdf_to_num(ctx, stream);
	symbolic = is_symbolic(ctx, pdf_dict_get(ctx, described_font(ctx, font), PDF_NAME(FontDescriptor)));
	place = (intptr_t)fz_hash_find(ctx, walk->file_of, &num) - 1;
	if (place < 0)
	{
		if (walk->file_len == walk->file_max)
		{
			int max = walk->file_max ? walk->file_max * 2 : 16;
			walk->files = fz_realloc_array(ctx, walk->files, max, font_file);
			walk->file_max = max;
		}
		file = &walk->files[walk->file_len];
		memset(file, 0, sizeof *file);
		file->gids = fz_calloc(ctx, 1, SET_BYTES);
		file->stream = pdf_keep_obj(ctx, stream);
		file->key = key;
		file->truetype = truetype;
		file->cid = cid;
		file->symbolic = symbolic;
		place = walk->file_len++;
		fz_hash_insert(ctx, walk->file_of, &num, (void *)(place + 1));
	}
	file = &walk->files[place];
	// Used in two ways, it cannot be cut for both.
	if (!key || file->key != key || file->truetype != truetype || file->cid != cid || file->symbolic != symbolic)
		file->keep = 1;
	return (int)place;
}

// The place of the font dict, read as desc.
static int find_face(fz_context *ctx, content_walk *walk, pdf_obj *dict, pdf_font_desc *desc)
{
	int num = pdf_to_num(ctx, dict);
	font_face *face;
	int i;

	if (num)
	{
		intptr_t place = (intptr_t)fz_hash_find(ctx, walk->face_of, &num);
		if (place)
			return (int)place - 1;
	}
	else
	{
		for (i = 0; i < walk->face_len; i++)
			if (!pdf_is_indirect(ctx, walk->faces[i].dict) && pdf_objcmp(ctx, walk->faces[i].dict, dict) == 0)
			{
				// Two alike, of which only one would be led to the new file.
				if (walk->faces[i].dict != dict && walk->faces[i].file >= 0)
					walk->files[walk->faces[i].file].keep = 1;
				return i;
			}
	}
	if (walk->face_len == walk->face_max)
	{
		int max = walk->face_max ? walk->face_max * 2 : 16;
		walk->faces = fz_realloc_array(ctx, walk->faces, max, font_face);
		walk->face_max = max;
	}
	i = find_file(ctx, walk, dict);
	face = &walk->faces[walk->face_len];
	memset(face, 0, sizeof *face);
	face->file = i;
	if (i >= 0)
		face->cids = fz_calloc(ctx, 1, SET_BYTES);
	face->dict = pdf_keep_obj(ctx, dict);
	face->desc = pdf_keep_font(ctx, desc);
	i = walk->face_len++;
	if (num)
		fz_hash_insert(ctx, walk->face_of, &num, (void *)(intptr_t)(i + 1));
	return i;
}

static void push_state(fz_context *ctx, walker *w)
{
	state *gs = fz_malloc_struct(ctx, state);

	*gs = *w->gs;
	gs->next = w->gs;
	w->gs = gs;
}

static void pop_state(fz_context *ctx, walker *w)
{
	state *gs = w->gs;

	w->gs = gs->next;
	fz_free(ctx, gs);
}

static float scale_of(const state *gs)
{
	return gs->placed ? fz_max(hypotf(gs->ctm.a, gs->ctm.b), hypotf(gs->ctm.c, gs->ctm.d)) : ANY_SIZE;
}

// Whether the content with this number is still to be gone through as things are now, which counts it as done.
static int is_new(fz_context *ctx, walker *w, int num)
{
	content_walk *walk = w->walk;
	form_key key = { num, w->gs->face };
	form_visit *visit = fz_hash_find(ctx, walk->visits, &key);
	float scale = scale_of(w->gs);

	if (!visit)
	{
		visit = fz_malloc_struct(ctx, form_visit);
		fz_try(ctx)
			fz_hash_insert(ctx, walk->visits, &key, visit);
		fz_catch(ctx)
		{
			fz_free(ctx, visit);
			fz_rethrow(ctx);
		}
	}
	else if (scale <= visit->scale * 1.01f)
		return 0;
	if (w->depth >= MAX_DEPTH || walk->forms >= MAX_FORMS)
	{
		walk->unsure = 1;
		return 0;
	}
	// Shown ever larger: enough of that.
	if (visit->visits >= MAX_VISITS)
	{
		w->gs->placed = 0;
		scale = ANY_SIZE;
	}
	fz_hash_insert(ctx, walk->seen, &num, walk);
	visit->scale = scale;
	visit->visits++;
	walk->forms++;
	return 1;
}

// Goes through content, whose own matrix is already in the state; letters if it is a buffer.
static void walk_content(fz_context *ctx, walker *w, pdf_obj *resources, pdf_obj *content, fz_buffer *letters)
{
	state *floor = w->floor;
	state *gs = w->gs;

	w->floor = gs;
	w->depth++;
	fz_try(ctx)
	{
		if (letters)
			pdf_process_glyph(ctx, &w->super, w->walk->doc, resources, letters);
		else
			pdf_process_contents(ctx, &w->super, w->walk->doc, resources, content, NULL, NULL);
	}
	fz_always(ctx)
	{
		while (w->gs != gs)
			pop_state(ctx, w);
		w->floor = floor;
		w->depth--;
	}
	fz_catch(ctx)
	{
		fz_rethrow_if(ctx, FZ_ERROR_SYSTEM);
		fz_report_error(ctx);
		w->walk->unsure = 1;
	}
}

static void walk_form(fz_context *ctx, walker *w, pdf_obj *form)
{
	pdf_obj *resources = pdf_dict_get(ctx, form, PDF_NAME(Resources));

	push_state(ctx, w);
	fz_try(ctx)
	{
		w->gs->ctm = fz_concat(pdf_dict_get_matrix(ctx, form, PDF_NAME(Matrix)), w->gs->ctm);
		if (is_new(ctx, w, pdf_to_num(ctx, form)))
			walk_content(ctx, w, resources, form, NULL);
	}
	fz_always(ctx)
		pop_state(ctx, w);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void walk_pattern(fz_context *ctx, walker *w, pdf_obj *pattern, pdf_obj *resources, fz_matrix matrix)
{
	push_state(ctx, w);
	fz_try(ctx)
	{
		// It lies on the page, not on what it fills.
		w->gs->ctm = matrix;
		w->gs->face = -1;
		if (is_new(ctx, w, pdf_to_num(ctx, pattern)))
			walk_content(ctx, w, resources, pattern, NULL);
	}
	fz_always(ctx)
		pop_state(ctx, w);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

// Goes through the letters of a Type 3 font, which are small pages of their own.
static void walk_letters(fz_context *ctx, walker *w, pdf_obj *dict, pdf_font_desc *desc)
{
	int i;

	if (!desc->font || !fz_font_t3_procs(ctx, desc->font))
		return;
	push_state(ctx, w);
	fz_try(ctx)
	{
		w->gs->placed = 0;
		w->gs->face = -1;
		if (is_new(ctx, w, pdf_to_num(ctx, dict)))
			for (i = 0; i < 256; i++)
				if (fz_font_t3_procs(ctx, desc->font)[i])
					walk_content(ctx, w, desc->font->t3resources, NULL, fz_font_t3_procs(ctx, desc->font)[i]);
	}
	fz_always(ctx)
		pop_state(ctx, w);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void walk_q(fz_context *ctx, pdf_processor *proc)
{
	push_state(ctx, (walker *)proc);
}

static void walk_Q(fz_context *ctx, pdf_processor *proc)
{
	walker *w = (walker *)proc;

	if (w->gs != w->floor)
		pop_state(ctx, w);
}

static void walk_cm(fz_context *ctx, pdf_processor *proc, float a, float b, float c, float d, float e, float f)
{
	walker *w = (walker *)proc;

	w->gs->ctm = fz_concat(fz_make_matrix(a, b, c, d, e, f), w->gs->ctm);
}

static void walk_gs_begin(fz_context *ctx, pdf_processor *proc, const char *name, pdf_obj *extgstate)
{
	((walker *)proc)->state_font = pdf_array_get(ctx, pdf_dict_get(ctx, extgstate, PDF_NAME(Font)), 0);
}

static void walk_gs_end(fz_context *ctx, pdf_processor *proc)
{
	((walker *)proc)->state_font = NULL;
}

static void walk_gs_SMask(fz_context *ctx, pdf_processor *proc, pdf_obj *smask, fz_colorspace *cs, float *bc, int luminosity, pdf_obj *tr)
{
	if (smask)
		walk_form(ctx, (walker *)proc, smask);
}

// Where the letters shown of the Type 3 font with this number are noted.
static unsigned char *letters_of(fz_context *ctx, content_walk *walk, int num)
{
	unsigned char *letters = fz_hash_find(ctx, walk->letters, &num);

	if (letters || !num)
		return letters;
	letters = fz_calloc(ctx, 1, 256 / 8);
	fz_try(ctx)
		fz_hash_insert(ctx, walk->letters, &num, letters);
	fz_catch(ctx)
	{
		fz_free(ctx, letters);
		fz_rethrow(ctx);
	}
	return letters;
}

static void walk_Tf(fz_context *ctx, pdf_processor *proc, const char *name, pdf_font_desc *font, float size)
{
	walker *w = (walker *)proc;
	pdf_obj *dict = w->state_font ? w->state_font : pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(Font), name);

	w->gs->face = -1;
	w->gs->letters = NULL;
	if (!font || !dict)
		return;
	if (pdf_name_eq(ctx, pdf_dict_get(ctx, dict, PDF_NAME(Subtype)), PDF_NAME(Type3)))
	{
		w->gs->letters = letters_of(ctx, w->walk, pdf_to_num(ctx, dict));
		walk_letters(ctx, w, dict, font);
	}
	else
		w->gs->face = find_face(ctx, w->walk, dict, font);
}

static void walk_string(fz_context *ctx, walker *w, unsigned char *text, size_t len)
{
	font_face *face;
	font_file *file;
	size_t at = 0;

	// Each byte is a letter of its own there.
	for (; w->gs->letters && at < len; at++)
		add_to(w->gs->letters, text[at]);
	if (w->gs->face < 0)
		return;
	face = &w->walk->faces[w->gs->face];
	if (face->file < 0 || !face->desc->encoding)
		return;
	file = &w->walk->files[face->file];
	while (at < len)
	{
		unsigned int code;
		int cid, gid;

		at += pdf_decode_cmap(face->desc->encoding, &text[at], &text[len], &code);
		cid = pdf_lookup_cmap(face->desc->encoding, code);
		if (cid < 0)
			continue;
		gid = pdf_font_cid_to_gid(ctx, face->desc, cid);
		if (cid > MAX_CODE || gid > MAX_CODE)
			file->keep = 1;
		else
		{
			add_to(face->cids, cid);
			if (gid >= 0)
				add_to(file->gids, gid);
		}
	}
}

static void walk_Tj(fz_context *ctx, pdf_processor *proc, char *str, size_t len)
{
	walk_string(ctx, (walker *)proc, (unsigned char *)str, len);
}

static void walk_TJ(fz_context *ctx, pdf_processor *proc, pdf_obj *array)
{
	int i, n = pdf_array_len(ctx, array);

	for (i = 0; i < n; i++)
	{
		pdf_obj *item = pdf_array_get(ctx, array, i);
		if (pdf_is_string(ctx, item))
			walk_string(ctx, (walker *)proc, (unsigned char *)pdf_to_str_buf(ctx, item), pdf_to_str_len(ctx, item));
	}
}

static void walk_dquote(fz_context *ctx, pdf_processor *proc, float aw, float ac, char *str, size_t len)
{
	walk_string(ctx, (walker *)proc, (unsigned char *)str, len);
}

static void walk_sc_pattern(fz_context *ctx, pdf_processor *proc, const char *name, pdf_pattern *pattern, int n, float *color)
{
	if (pattern && pattern->contents)
		walk_pattern(ctx, (walker *)proc, pattern->contents, pattern->resources, pattern->matrix);
}

static void see_gradient(fz_context *ctx, walker *w, pdf_obj *gradient)
{
	int num = pdf_to_num(ctx, gradient);

	if (num)
		fz_hash_insert(ctx, w->walk->seen, &num, w->walk);
}

static void walk_sh(fz_context *ctx, pdf_processor *proc, const char *name, fz_shade *shade)
{
	see_gradient(ctx, (walker *)proc, pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(Shading), name));
}

static void walk_sc_shade(fz_context *ctx, pdf_processor *proc, const char *name, fz_shade *shade)
{
	pdf_obj *pattern = pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(Pattern), name);

	see_gradient(ctx, (walker *)proc, pdf_dict_get(ctx, pattern, PDF_NAME(Shading)));
}

static void walk_Do_image(fz_context *ctx, pdf_processor *proc, const char *name, fz_image *image)
{
	walker *w = (walker *)proc;
	int num = pdf_to_num(ctx, pdf_lookup_resource(ctx, proc->rstack, PDF_NAME(XObject), name));
	picture_size *size;

	if (!num)
		return;
	size = fz_hash_find(ctx, w->walk->pictures, &num);
	if (!size)
	{
		size = fz_malloc_struct(ctx, picture_size);
		fz_try(ctx)
			fz_hash_insert(ctx, w->walk->pictures, &num, size);
		fz_catch(ctx)
		{
			fz_free(ctx, size);
			fz_rethrow(ctx);
		}
	}
	size->width = fz_max(size->width, w->gs->placed ? hypotf(w->gs->ctm.a, w->gs->ctm.b) : ANY_SIZE);
	size->height = fz_max(size->height, w->gs->placed ? hypotf(w->gs->ctm.c, w->gs->ctm.d) : ANY_SIZE);
}

static void walk_Do_form(fz_context *ctx, pdf_processor *proc, const char *name, pdf_obj *form)
{
	walk_form(ctx, (walker *)proc, form);
}

static void drop_walker(fz_context *ctx, pdf_processor *proc)
{
	walker *w = (walker *)proc;

	while (w->gs)
		pop_state(ctx, w);
}

static walker *new_walker(fz_context *ctx, content_walk *walk, fz_matrix ctm, int placed)
{
	walker *w = pdf_new_processor(ctx, sizeof *w);

	w->super.drop_processor = drop_walker;
	w->super.op_q = walk_q;
	w->super.op_Q = walk_Q;
	w->super.op_cm = walk_cm;
	w->super.op_gs_begin = walk_gs_begin;
	w->super.op_gs_end = walk_gs_end;
	w->super.op_gs_SMask = walk_gs_SMask;
	w->super.op_Tf = walk_Tf;
	w->super.op_Tj = walk_Tj;
	w->super.op_TJ = walk_TJ;
	w->super.op_squote = walk_Tj;
	w->super.op_dquote = walk_dquote;
	w->super.op_SC_pattern = walk_sc_pattern;
	w->super.op_sc_pattern = walk_sc_pattern;
	w->super.op_SC_shade = walk_sc_shade;
	w->super.op_sc_shade = walk_sc_shade;
	w->super.op_sh = walk_sh;
	w->super.op_Do_image = walk_Do_image;
	w->super.op_Do_form = walk_Do_form;
	w->walk = walk;
	fz_try(ctx)
		w->gs = fz_malloc_struct(ctx, state);
	fz_catch(ctx)
	{
		pdf_drop_processor(ctx, &w->super);
		fz_rethrow(ctx);
	}
	w->gs->ctm = ctm;
	w->gs->placed = placed;
	w->gs->face = -1;
	w->floor = w->gs;
	return w;
}

static void drop_after(fz_context *ctx, walker *w)
{
	if (!w)
		return;
	// Given up half way, it is not to warn about that.
	w->super.close_processor = NULL;
	w->super.closed = 1;
	pdf_drop_processor(ctx, &w->super);
}

void walk_page(fz_context *ctx, content_walk *walk, int number)
{
	pdf_page *page = NULL;
	walker *w = NULL;
	pdf_annot *annot;
	int widgets;

	fz_var(page);
	fz_var(w);
	show_all_layers(1);
	fz_try(ctx)
	{
		float unit;
		page = pdf_load_page(ctx, walk->doc, number);
		unit = pdf_dict_get_real_default(ctx, page->obj, PDF_NAME(UserUnit), 1);
		w = new_walker(ctx, walk, fz_scale(unit, unit), 1);
		walk_content(ctx, w, pdf_page_resources(ctx, page), pdf_page_contents(ctx, page), NULL);
		for (widgets = 0; widgets < 2; widgets++)
			for (annot = widgets ? pdf_first_widget(ctx, page) : pdf_first_annot(ctx, page); annot; annot = pdf_next_annot(ctx, annot))
				pdf_process_annot(ctx, &w->super, annot, NULL);
	}
	fz_always(ctx)
	{
		show_all_layers(0);
		drop_after(ctx, w);
		fz_drop_page(ctx, (fz_page *)page);
	}
	fz_catch(ctx)
	{
		walk->unsure = 1;
		fz_rethrow(ctx);
	}
}

void walk_object(fz_context *ctx, content_walk *walk, int num)
{
	pdf_obj *object = NULL;
	pdf_font_desc *font = NULL;
	walker *w = NULL;

	// What a page came to was gone through as it is shown.
	if (fz_hash_find(ctx, walk->seen, &num))
		return;

	fz_var(object);
	fz_var(font);
	fz_var(w);
	show_all_layers(1);
	fz_try(ctx)
	{
		object = pdf_new_indirect(ctx, walk->doc, num, 0);
		w = new_walker(ctx, walk, fz_identity, 0);
		if (pdf_name_eq(ctx, pdf_dict_get(ctx, object, PDF_NAME(Subtype)), PDF_NAME(Type3)))
		{
			// One without resources has those of the page that uses it, and MuPDF reads it only there.
			if (pdf_dict_get(ctx, object, PDF_NAME(Resources)))
			{
				font = pdf_load_font(ctx, walk->doc, NULL, object);
				walk_letters(ctx, w, object, font);
			}
		}
		else if (pdf_to_int(ctx, pdf_dict_gets(ctx, object, "PatternType")) == 1)
			walk_pattern(ctx, w, object, pdf_dict_get(ctx, object, PDF_NAME(Resources)), fz_identity);
		else
			walk_form(ctx, w, object);
	}
	fz_always(ctx)
	{
		show_all_layers(0);
		drop_after(ctx, w);
		pdf_drop_font(ctx, font);
		pdf_drop_obj(ctx, object);
	}
	fz_catch(ctx)
	{
		walk->unsure = 1;
		fz_rethrow(ctx);
	}
}

int is_drawn(fz_context *ctx, content_walk *walk, int num)
{
	return fz_hash_find(ctx, walk->seen, &num) || fz_hash_find(ctx, walk->pictures, &num);
}

const unsigned char *drawn_letters(fz_context *ctx, content_walk *walk, int num)
{
	return fz_hash_find(ctx, walk->letters, &num);
}

// Fonts new text in form fields is written with stay whole.
static void keep_form_fonts(fz_context *ctx, content_walk *walk)
{
	pdf_obj *fonts = pdf_dict_getp(ctx, pdf_trailer(ctx, walk->doc), "Root/AcroForm/DR/Font");
	int i, place, n = pdf_dict_len(ctx, fonts);

	for (i = 0; i < n; i++)
	{
		place = find_file(ctx, walk, pdf_dict_get_val(ctx, fonts, i));
		if (place >= 0)
			walk->files[place].keep = 1;
	}
}

static void sum_points(fz_md5 *sum, char op, const float *points, int n)
{
	fz_md5_update(sum, (const unsigned char *)&op, 1);
	fz_md5_update(sum, (const unsigned char *)points, n * sizeof(float));
}

static void sum_move(fz_context *ctx, void *arg, float x, float y)
{
	float points[] = { x, y };
	sum_points(arg, 'm', points, 2);
}

static void sum_line(fz_context *ctx, void *arg, float x, float y)
{
	float points[] = { x, y };
	sum_points(arg, 'l', points, 2);
}

static void sum_curve(fz_context *ctx, void *arg, float x1, float y1, float x2, float y2, float x3, float y3)
{
	float points[] = { x1, y1, x2, y2, x3, y3 };
	sum_points(arg, 'c', points, 6);
}

static void sum_close(fz_context *ctx, void *arg)
{
	sum_points(arg, 'h', NULL, 0);
}

void sum_outline(fz_context *ctx, fz_font *font, int gid, unsigned char digest[16])
{
	static const fz_path_walker functions = { sum_move, sum_line, sum_curve, sum_close };
	fz_path *path = fz_outline_glyph(ctx, font, gid, fz_identity);
	fz_md5 sum;

	fz_md5_init(&sum);
	fz_try(ctx)
		if (path)
			fz_walk_path(ctx, path, &functions, &sum);
	fz_always(ctx)
		fz_drop_path(ctx, path);
	fz_catch(ctx)
		fz_rethrow(ctx);
	fz_md5_final(&sum, digest);
}

// Whether every letter used of face is the same in desc.
static int has_same_letters(fz_context *ctx, const font_face *face, pdf_font_desc *desc)
{
	unsigned char before[16], after[16];
	int cid;

	if (!desc->font || !face->desc->font)
		return 0;
	for (cid = 0; cid <= MAX_CODE; cid++)
	{
		int old_gid, new_gid;
		if (!is_in(face->cids, cid))
			continue;
		old_gid = pdf_font_cid_to_gid(ctx, face->desc, cid);
		new_gid = pdf_font_cid_to_gid(ctx, desc, cid);
		if (old_gid < 0 && new_gid < 0)
			continue;
		if ((old_gid < 0) != (new_gid < 0))
			return 0;
		if (fz_advance_glyph(ctx, face->desc->font, old_gid, 0) != fz_advance_glyph(ctx, desc->font, new_gid, 0))
			return 0;
		sum_outline(ctx, face->desc->font, old_gid, before);
		sum_outline(ctx, desc->font, new_gid, after);
		if (memcmp(before, after, sizeof before))
			return 0;
	}
	return 1;
}

// Reads the font of face with stream in place of its file, changing nothing in the document.
static pdf_font_desc *load_with(fz_context *ctx, content_walk *walk, const font_face *face, pdf_obj *key, pdf_obj *stream)
{
	pdf_obj *described = described_font(ctx, face->dict);
	pdf_obj *font = NULL, *descendant = NULL, *descriptor = NULL, *list = NULL;
	pdf_font_desc *desc = NULL;

	fz_var(font);
	fz_var(descendant);
	fz_var(descriptor);
	fz_var(list);
	fz_try(ctx)
	{
		descriptor = pdf_copy_dict(ctx, pdf_dict_get(ctx, described, PDF_NAME(FontDescriptor)));
		pdf_dict_put(ctx, descriptor, key, stream);
		font = pdf_copy_dict(ctx, face->dict);
		if (described != face->dict)
		{
			descendant = pdf_copy_dict(ctx, described);
			pdf_dict_put(ctx, descendant, PDF_NAME(FontDescriptor), descriptor);
			list = pdf_new_array(ctx, walk->doc, 1);
			pdf_array_push(ctx, list, descendant);
			pdf_dict_put(ctx, font, PDF_NAME(DescendantFonts), list);
		}
		else
			pdf_dict_put(ctx, font, PDF_NAME(FontDescriptor), descriptor);
		desc = pdf_load_font(ctx, walk->doc, NULL, font);
	}
	fz_always(ctx)
	{
		pdf_drop_obj(ctx, list);
		pdf_drop_obj(ctx, descriptor);
		pdf_drop_obj(ctx, descendant);
		pdf_drop_obj(ctx, font);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return desc;
}

// Puts prefix, which says that a font was cut, before the name dict has for key.
static void put_cut_name(fz_context *ctx, pdf_obj *dict, pdf_obj *key, const char *prefix)
{
	const char *name = pdf_dict_get_name(ctx, dict, key);
	char *cut;

	if (!*name || is_cut_name(name))
		return;
	cut = fz_asprintf(ctx, "%s+%s", prefix, name);
	fz_try(ctx)
		pdf_dict_put_name(ctx, dict, key, cut);
	fz_always(ctx)
		fz_free(ctx, cut);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

// Leads every font with this file to stream instead, if all have the letters they use in it.
static int use_cut_file(fz_context *ctx, content_walk *walk, int place, pdf_obj *stream, const char *prefix)
{
	font_file *file = &walk->files[place];
	pdf_font_desc *desc = NULL;
	int i, same = 1;

	fz_var(desc);
	for (i = 0; i < walk->face_len && same; i++)
	{
		if (walk->faces[i].file != place)
			continue;
		fz_try(ctx)
		{
			desc = load_with(ctx, walk, &walk->faces[i], file->key, stream);
			same = has_same_letters(ctx, &walk->faces[i], desc);
		}
		fz_always(ctx)
		{
			pdf_drop_font(ctx, desc);
			desc = NULL;
		}
		fz_catch(ctx)
			fz_rethrow(ctx);
	}
	if (!same)
		return 0;
	for (i = 0; i < walk->face_len; i++)
	{
		pdf_obj *described, *descriptor;
		if (walk->faces[i].file != place)
			continue;
		described = described_font(ctx, walk->faces[i].dict);
		descriptor = pdf_dict_get(ctx, described, PDF_NAME(FontDescriptor));
		pdf_dict_put(ctx, descriptor, file->key, stream);
		put_cut_name(ctx, descriptor, PDF_NAME(FontName), prefix);
		put_cut_name(ctx, described, PDF_NAME(BaseFont), prefix);
		if (described != walk->faces[i].dict)
			put_cut_name(ctx, walk->faces[i].dict, PDF_NAME(BaseFont), prefix);
	}
	return 1;
}

static int cut_font(fz_context *ctx, content_walk *walk, int place)
{
	font_file *file = &walk->files[place];
	fz_buffer *whole = NULL, *cut = NULL, *packed = NULL;
	pdf_obj *dict = NULL, *stream = NULL;
	int *gids = NULL;
	unsigned char digest[16];
	char prefix[7];
	int i, len = 0, done = 0;

	fz_var(whole);
	fz_var(cut);
	fz_var(packed);
	fz_var(dict);
	fz_var(stream);
	fz_var(gids);
	fz_try(ctx)
	{
		size_t packed_len;
		unsigned char *data;

		gids = fz_malloc_array(ctx, MAX_CODE + 1, int);
		// What readers show for a letter the font does not have.
		add_to(file->gids, 0);
		for (i = 0; i <= MAX_CODE; i++)
			if (is_in(file->gids, i))
				gids[len++] = i;
		whole = pdf_load_stream(ctx, file->stream);
		if (len > 1 && whole->len > 0)
		{
			if (file->truetype)
				cut = fz_subset_ttf_for_gids(ctx, whole, gids, len, file->symbolic, file->cid);
			else
				cut = fz_subset_cff_for_gids(ctx, whole, gids, len, file->symbolic, file->cid);
			data = fz_new_deflated_data(ctx, &packed_len, cut->data, cut->len, FZ_DEFLATE_BEST);
			packed = fz_new_buffer_from_data(ctx, data, packed_len);
			if (packed_len < (size_t)pdf_dict_get_int64(ctx, file->stream, PDF_NAME(Length)))
			{
				fz_md5_buffer(ctx, cut, digest);
				for (i = 0; i < 6; i++)
					prefix[i] = 'A' + digest[i] % 26;
				prefix[6] = 0;
				dict = pdf_new_dict(ctx, walk->doc, 4);
				pdf_dict_put(ctx, dict, PDF_NAME(Filter), PDF_NAME(FlateDecode));
				if (file->key == PDF_NAME(FontFile2))
					pdf_dict_put_int(ctx, dict, PDF_NAME(Length1), cut->len);
				else
					pdf_dict_put(ctx, dict, PDF_NAME(Subtype), pdf_dict_get(ctx, file->stream, PDF_NAME(Subtype)));
				stream = pdf_add_stream(ctx, walk->doc, packed, dict, 1);
				done = use_cut_file(ctx, walk, place, stream, prefix);
				if (!done)
					pdf_delete_object(ctx, walk->doc, pdf_to_num(ctx, stream));
			}
		}
	}
	fz_always(ctx)
	{
		fz_free(ctx, gids);
		fz_drop_buffer(ctx, whole);
		fz_drop_buffer(ctx, cut);
		fz_drop_buffer(ctx, packed);
		pdf_drop_obj(ctx, dict);
		pdf_drop_obj(ctx, stream);
	}
	fz_catch(ctx)
	{
		// Most fonts MuPDF cannot cut have something wrong with them; they stay as they are.
		fz_rethrow_if(ctx, FZ_ERROR_SYSTEM);
		fz_report_error(ctx);
		return 0;
	}
	return done;
}

int cut_fonts(fz_context *ctx, content_walk *walk)
{
	int i, n, done = 0;

	if (walk->unsure)
		return 0;
	keep_form_fonts(ctx, walk);
	n = walk->file_len;
	for (i = 0; i < n; i++)
		if (!walk->files[i].keep)
			done += cut_font(ctx, walk, i);
	return done;
}

typedef struct
{
	picture_size_fn *fn;
	void *arg;
	int unsure;
} size_report;

static void report_size(fz_context *ctx, void *arg, void *key, int keylen, void *value)
{
	size_report *report = arg;
	picture_size *size = value;
	int num;

	memcpy(&num, key, sizeof num);
	report->fn(ctx, report->arg, num, report->unsure ? ANY_SIZE : size->width, report->unsure ? ANY_SIZE : size->height);
}

void picture_sizes(fz_context *ctx, content_walk *walk, picture_size_fn *fn, void *arg)
{
	size_report report = { fn, arg, walk->unsure };

	fz_hash_for_each(ctx, walk->pictures, &report, report_size);
}

static void count_one(fz_context *ctx, void *arg, void *key, int keylen, void *value)
{
	++*(int *)arg;
}

int count_pictures(fz_context *ctx, content_walk *walk)
{
	int count = 0;

	fz_hash_for_each(ctx, walk->pictures, &count, count_one);
	return count;
}
