// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Writes fonts into documents with only the letters a text uses (docs/adr/0078-fonts-for-added-text.md).
//
// MuPDF embeds the whole file of a font it draws text with: 24 MB for a word of Japanese. And it tells readers what a glyph
// stands for only as far as the font's own table does, which does not know the shaped letters of Arabic or Hindi, nor two
// letters joined into one. Here the text is gone through first, so both are known: which glyphs it uses, and what for.
//
// The linker sends the calls of other files here (--wrap in build.gradle.kts), so MuPDF stays unmodified: the looks of text
// boxes and stamps are written with fonts cut to their letters. A font that cannot be cut is embedded as MuPDF does it.

#include "text_fonts.h"
#include "cff_numbers.h"
#include "compressing.h"

#include <ft2build.h>
#include FT_FREETYPE_H
#include FT_TRUETYPE_TABLES_H

#include <hb-ot.h>
#include <hb-subset.h>

#include <string.h>

#define MAX_GLYPHS 65536
// Keeps the fonts written here apart from MuPDF's own in its table of fonts added (PDF_SIMPLE_FONT_RESOURCE and the like).
#define CUT_FONT_RESOURCE 100
#define ENTRIES_PER_BLOCK 100

// What a glyph stands for: len characters from at on.
typedef struct
{
	int used;
	int at;
	int len;
} glyph_text;

typedef struct
{
	fz_font *font;
	int glyphs;
	glyph_text *texts;
} font_letters;

struct text_letters
{
	font_letters *fonts;
	int font_len, font_cap;
	int *characters;
	int character_len, character_cap;
};

typedef struct
{
	fz_device super;
	text_letters *letters;
} letter_device;

// The letters of the text being drawn into a document on this thread, if they are known.
static _Thread_local text_letters *letters_drawn;
// What MuPDF writes the rich text of an annotation with on this thread.
static _Thread_local fz_device *rich_text_device;

int draws_known_letters(void)
{
	return letters_drawn != NULL;
}

text_letters *new_text_letters(fz_context *ctx)
{
	return fz_malloc_struct(ctx, text_letters);
}

void drop_text_letters(fz_context *ctx, text_letters *letters)
{
	int i;

	if (letters == NULL)
		return;
	for (i = 0; i < letters->font_len; i++)
	{
		fz_drop_font(ctx, letters->fonts[i].font);
		fz_free(ctx, letters->fonts[i].texts);
	}
	fz_free(ctx, letters->fonts);
	fz_free(ctx, letters->characters);
	fz_free(ctx, letters);
}

static font_letters *find_letters(text_letters *letters, const fz_font *font)
{
	int i;

	for (i = 0; i < letters->font_len; i++)
		if (letters->fonts[i].font == font)
			return &letters->fonts[i];
	return NULL;
}

static font_letters *letters_of(fz_context *ctx, text_letters *letters, fz_font *font)
{
	font_letters *found = find_letters(letters, font);

	if (found != NULL)
		return found;
	if (letters->font_len == letters->font_cap)
	{
		int cap = letters->font_cap ? letters->font_cap * 2 : 4;
		letters->fonts = fz_realloc_array(ctx, letters->fonts, cap, font_letters);
		letters->font_cap = cap;
	}
	found = &letters->fonts[letters->font_len];
	found->glyphs = fz_mini(font->glyph_count, MAX_GLYPHS);
	found->texts = fz_calloc(ctx, fz_maxi(found->glyphs, 1), sizeof(glyph_text));
	found->font = fz_keep_font(ctx, font);
	letters->font_len++;
	return found;
}

static void add_character(fz_context *ctx, text_letters *letters, int c)
{
	if (letters->character_len == letters->character_cap)
	{
		int cap = letters->character_cap ? letters->character_cap * 2 : 256;
		letters->characters = fz_realloc_array(ctx, letters->characters, cap, int);
		letters->character_cap = cap;
	}
	letters->characters[letters->character_len++] = c;
}

// A character can take several glyphs, of which the first stands for it, and a glyph can stand for several characters, which
// then follow it without one of their own.
static void add_span(fz_context *ctx, text_letters *letters, const fz_text_span *span)
{
	font_letters *fonts;
	// The glyph whose characters are being read for the first time.
	glyph_text *open = NULL;
	int i;

	if (span->font == NULL || span->font->t3procs != NULL)
		return;
	fonts = letters_of(ctx, letters, span->font);
	for (i = 0; i < span->len; i++)
	{
		int gid = span->items[i].gid;
		int c = span->items[i].ucs;

		if (gid >= 0 && gid < fonts->glyphs)
		{
			glyph_text *text = &fonts->texts[gid];
			text->used = 1;
			if (c > 0)
			{
				open = text->len == 0 ? text : NULL;
				if (open != NULL)
					open->at = letters->character_len;
			}
		}
		if (open != NULL && c > 0)
		{
			add_character(ctx, letters, c);
			open->len++;
		}
	}
}

static void add_text(fz_context *ctx, fz_device *dev, const fz_text *text)
{
	const fz_text_span *span;

	for (span = text->head; span != NULL; span = span->next)
		add_span(ctx, ((letter_device *)dev)->letters, span);
}

static void letter_fill_text(fz_context *ctx, fz_device *dev, const fz_text *text, fz_matrix ctm, fz_colorspace *cs, const float *color, float alpha, fz_color_params params)
{
	add_text(ctx, dev, text);
}

static void letter_stroke_text(fz_context *ctx, fz_device *dev, const fz_text *text, const fz_stroke_state *stroke, fz_matrix ctm, fz_colorspace *cs, const float *color, float alpha, fz_color_params params)
{
	add_text(ctx, dev, text);
}

static void letter_clip_text(fz_context *ctx, fz_device *dev, const fz_text *text, fz_matrix ctm, fz_rect scissor)
{
	add_text(ctx, dev, text);
}

static void letter_clip_stroke_text(fz_context *ctx, fz_device *dev, const fz_text *text, const fz_stroke_state *stroke, fz_matrix ctm, fz_rect scissor)
{
	add_text(ctx, dev, text);
}

static void letter_ignore_text(fz_context *ctx, fz_device *dev, const fz_text *text, fz_matrix ctm)
{
	add_text(ctx, dev, text);
}

fz_device *new_letter_device(fz_context *ctx, text_letters *letters)
{
	letter_device *dev = fz_new_derived_device(ctx, letter_device);

	dev->super.fill_text = letter_fill_text;
	dev->super.stroke_text = letter_stroke_text;
	dev->super.clip_text = letter_clip_text;
	dev->super.clip_stroke_text = letter_clip_stroke_text;
	dev->super.ignore_text = letter_ignore_text;
	dev->letters = letters;
	return &dev->super;
}

typedef enum { NO_FILE, TRUETYPE_FILE, CFF_FILE } font_file_kind;

// Whether the glyphs are as wide and look the same in cut, a font made of file, as in font.
static int has_same_glyphs(fz_context *ctx, fz_font *font, fz_buffer *file, const int *gids, int len)
{
	unsigned char before[16], after[16];
	fz_font *cut = fz_new_font_from_buffer(ctx, NULL, file, 0, 0);
	int i, same = 1;

	fz_try(ctx)
	{
		for (i = 0; i < len && same; i++)
		{
			sum_outline(ctx, font, gids[i], before);
			sum_outline(ctx, cut, gids[i], after);
			same = !memcmp(before, after, sizeof before) &&
				fz_advance_glyph(ctx, font, gids[i], 0) == fz_advance_glyph(ctx, cut, gids[i], 0);
		}
	}
	fz_always(ctx)
		fz_drop_font(ctx, cut);
	fz_catch(ctx)
		fz_rethrow(ctx);
	return same;
}

// Whether glyphs are found by numbers that stay theirs whatever their places in the font.
static int is_numbered(hb_face_t *face)
{
	hb_blob_t *blob = hb_face_reference_table(face, HB_TAG('C', 'F', 'F', ' '));
	unsigned int len;
	const char *data = hb_blob_get_data(blob, &len);
	int numbered = has_cff_numbers((const unsigned char *)data, len);

	hb_blob_destroy(blob);
	return numbered;
}

static fz_buffer *copy_blob(fz_context *ctx, hb_blob_t *blob)
{
	unsigned int len;
	const char *data = hb_blob_get_data(blob, &len);

	return len > 0 ? fz_new_buffer_from_copied_data(ctx, (const unsigned char *)data, len) : NULL;
}

// Tables that say how letters are chosen and placed, which is settled in a document, and what the font is called.
static const hb_tag_t tables_left_out[] = {
	HB_TAG('G', 'S', 'U', 'B'), HB_TAG('G', 'P', 'O', 'S'), HB_TAG('G', 'D', 'E', 'F'), HB_TAG('k', 'e', 'r', 'n'),
	HB_TAG('B', 'A', 'S', 'E'), HB_TAG('J', 'S', 'T', 'F'), HB_TAG('M', 'A', 'T', 'H'), HB_TAG('S', 'T', 'A', 'T'),
	HB_TAG('V', 'O', 'R', 'G'), HB_TAG('v', 'h', 'e', 'a'), HB_TAG('v', 'm', 't', 'x'), HB_TAG('c', 'm', 'a', 'p'),
	HB_TAG('n', 'a', 'm', 'e'), HB_TAG('p', 'o', 's', 't'), HB_TAG('O', 'S', '/', '2'), HB_TAG('m', 'e', 't', 'a'),
	HB_TAG('D', 'S', 'I', 'G'), HB_TAG('g', 'a', 's', 'p'), HB_TAG('h', 'd', 'm', 'x'), HB_TAG('L', 'T', 'S', 'H'),
};

// A face of a font in the bare CFF format, as MuPDF's own fonts are: HarfBuzz reads it as a table of a file.
static hb_face_t *bare_cff_face(hb_blob_t *blob, int glyphs)
{
	const char sizes[] = { 0, 0, 0x50, 0, (char)(glyphs >> 8), (char)glyphs };
	hb_blob_t *maxp = hb_blob_create_or_fail(sizes, sizeof sizes, HB_MEMORY_MODE_DUPLICATE, NULL, NULL);
	hb_face_t *face = hb_face_builder_create();

	if (maxp == NULL || !hb_face_builder_add_table(face, HB_TAG('C', 'F', 'F', ' '), blob) ||
		!hb_face_builder_add_table(face, HB_TAG('m', 'a', 'x', 'p'), maxp))
	{
		hb_face_destroy(face);
		face = NULL;
	}
	hb_blob_destroy(maxp);
	return face;
}

static int is_bare_cff(const fz_buffer *file)
{
	// The version of the format, and then how long its header is.
	return file->len >= 4 && file->data[0] == 1 && file->data[1] == 0 && file->data[2] >= 4;
}

// HarfBuzz cuts fonts here, not MuPDF, whose own cutter fails with the large ones of Chinese, Japanese and Korean: it takes
// negative numbers of subroutines for positive ones. It is the calls between fz_hb_lock and fz_hb_unlock that use it, and
// nothing there may throw.
static hb_face_t *cut_face(const fz_font *font, const int *gids, int len)
{
	const fz_buffer *file = font->buffer;
	hb_blob_t *blob = hb_blob_create_or_fail((const char *)file->data, file->len, HB_MEMORY_MODE_READONLY, NULL, NULL);
	hb_face_t *face = blob == NULL ? NULL :
		is_bare_cff(file) ? bare_cff_face(blob, font->glyph_count) : hb_face_create_or_fail(blob, font->subfont);
	hb_subset_input_t *input = face != NULL ? hb_subset_input_create_or_fail() : NULL;
	hb_face_t *cut = NULL;
	size_t i;

	if (input != NULL)
	{
		hb_set_t *glyphs = hb_subset_input_glyph_set(input);
		hb_set_t *left_out = hb_subset_input_set(input, HB_SUBSET_SETS_DROP_TABLE_TAG);

		for (i = 0; i < (size_t)len; i++)
			hb_set_add(glyphs, gids[i]);
		for (i = 0; i < sizeof tables_left_out / sizeof *tables_left_out; i++)
			hb_set_add(left_out, tables_left_out[i]);
		hb_subset_input_set_flags(input, (is_numbered(face) ? 0 : HB_SUBSET_FLAGS_RETAIN_GIDS) |
			HB_SUBSET_FLAGS_NOTDEF_OUTLINE | HB_SUBSET_FLAGS_NO_LAYOUT_CLOSURE | HB_SUBSET_FLAGS_DESUBROUTINIZE |
			HB_SUBSET_FLAGS_DOWNGRADE_CFF2);
		// A font whose weight can be chosen is drawn in its own.
		if (!hb_ot_var_has_data(face) || hb_subset_input_pin_all_axes_to_default(input, face))
			cut = hb_subset_or_fail(face, input);
	}
	hb_subset_input_destroy(input);
	hb_face_destroy(face);
	hb_blob_destroy(blob);
	return cut;
}

// The file of font with only the glyphs gids in it, under the numbers they have, or NULL if it cannot be cut. A CFF font is
// taken out of the file it is in, as every reader of PDF knows it so.
static fz_buffer *cut_file(fz_context *ctx, fz_font *font, const int *gids, int len, font_file_kind *kind)
{
	hb_face_t *face = NULL;
	hb_blob_t *blob = NULL;
	fz_buffer *cut = NULL;

	fz_var(face);
	fz_var(blob);
	fz_var(cut);
	fz_hb_lock(ctx);
	fz_try(ctx)
	{
		face = cut_face(font, gids, len);
		if (face != NULL)
		{
			blob = hb_face_reference_table(face, HB_TAG('C', 'F', 'F', ' '));
			*kind = hb_blob_get_length(blob) > 0 ? CFF_FILE : TRUETYPE_FILE;
			if (*kind == TRUETYPE_FILE)
			{
				hb_blob_destroy(blob);
				blob = hb_face_reference_blob(face);
			}
			cut = copy_blob(ctx, blob);
		}
	}
	fz_always(ctx)
	{
		hb_blob_destroy(blob);
		hb_face_destroy(face);
		fz_hb_unlock(ctx);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);

	fz_try(ctx)
	{
		if (cut != NULL && *kind == CFF_FILE)
		{
			fz_buffer *numbered = with_cff_numbers(ctx, cut, gids, len);
			if (numbered != NULL)
			{
				fz_drop_buffer(ctx, cut);
				cut = numbered;
			}
		}
		if (cut != NULL && !has_same_glyphs(ctx, font, cut, gids, len))
		{
			fz_warn(ctx, "%s changes when it is cut", font->name);
			fz_drop_buffer(ctx, cut);
			cut = NULL;
		}
	}
	fz_catch(ctx)
	{
		fz_drop_buffer(ctx, cut);
		// It stays whole then.
		fz_rethrow_if(ctx, FZ_ERROR_SYSTEM);
		fz_report_error(ctx);
		return NULL;
	}
	return cut;
}

// Adds a stream with data, packed, and dict, which it takes over.
static pdf_obj *add_packed(fz_context *ctx, pdf_document *doc, fz_buffer *data, pdf_obj *dict)
{
	fz_buffer *packed = NULL;
	pdf_obj *stream = NULL;

	fz_var(packed);
	fz_try(ctx)
	{
		size_t len;
		unsigned char *bytes = fz_new_deflated_data(ctx, &len, data->data, data->len, FZ_DEFLATE_BEST);
		packed = fz_new_buffer_from_data(ctx, bytes, len);
		pdf_dict_put(ctx, dict, PDF_NAME(Filter), PDF_NAME(FlateDecode));
		stream = pdf_add_stream(ctx, doc, packed, dict, 1);
	}
	fz_always(ctx)
	{
		fz_drop_buffer(ctx, packed);
		pdf_drop_obj(ctx, dict);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return stream;
}

void append_utf16(fz_context *ctx, fz_buffer *out, int c)
{
	if (c > 0xFFFF)
		fz_append_printf(ctx, out, "%04x%04x", 0xD800 + ((c - 0x10000) >> 10), 0xDC00 + ((c - 0x10000) & 0x3FF));
	else
		fz_append_printf(ctx, out, "%04x", c);
}

// The character for the letters lam and alef (which has three more forms) drawn joined, or 0 for any others. Several readers
// turn round the two letters of such a glyph together with their word, and read its one character right.
static int joined_lam_alef(const int *letters, int len)
{
	if (len != 2 || letters[0] != 0x0644)
		return 0;
	switch (letters[1])
	{
	case 0x0622: return 0xFEF5;
	case 0x0623: return 0xFEF7;
	case 0x0625: return 0xFEF9;
	case 0x0627: return 0xFEFB;
	default: return 0;
	}
}

// What each glyph stands for, as readers look it up to search and copy text.
static pdf_obj *add_meanings(fz_context *ctx, pdf_document *doc, const text_letters *letters, const font_letters *fonts, const int *gids, int len)
{
	fz_buffer *out = fz_new_buffer(ctx, 1024);
	pdf_obj *stream = NULL;
	int i, k, left = 0, in_block = 0;

	fz_try(ctx)
	{
		fz_append_string(ctx, out, "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
			"/CIDSystemInfo <</Registry(Adobe)/Ordering(UCS)/Supplement 0>> def\n"
			"/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
			"1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
		for (i = 0; i < len; i++)
			left += fonts->texts[gids[i]].len > 0;
		for (i = 0; i < len; i++)
		{
			const glyph_text *text = &fonts->texts[gids[i]];
			const int *stands_for = letters->characters + text->at;
			int joined;
			if (text->len == 0)
				continue;
			if (in_block == 0)
			{
				in_block = fz_mini(left, ENTRIES_PER_BLOCK);
				fz_append_printf(ctx, out, "%d beginbfchar\n", in_block);
			}
			fz_append_printf(ctx, out, "<%04x> <", gids[i]);
			joined = joined_lam_alef(stands_for, text->len);
			if (joined)
				append_utf16(ctx, out, joined);
			for (k = 0; k < text->len && !joined; k++)
				append_utf16(ctx, out, stands_for[k]);
			fz_append_string(ctx, out, ">\n");
			left--;
			if (--in_block == 0)
				fz_append_string(ctx, out, "endbfchar\n");
		}
		fz_append_string(ctx, out, "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n");
		stream = add_packed(ctx, doc, out, pdf_new_dict(ctx, doc, 2));
	}
	fz_always(ctx)
		fz_drop_buffer(ctx, out);
	fz_catch(ctx)
		fz_rethrow(ctx);
	return stream;
}

static float per_thousand(FT_Face face, int units)
{
	return face->units_per_EM ? units * 1000.0f / face->units_per_EM : units;
}

// Whether the document says that it follows PDF/A-1, as an element or an attribute of its XMP.
static int is_first_archive_part(fz_context *ctx, pdf_document *doc)
{
	pdf_obj *metadata = pdf_dict_getl(ctx, pdf_trailer(ctx, doc), PDF_NAME(Root), PDF_NAME(Metadata), NULL);
	fz_buffer *packet = NULL;
	int found = 0;

	if (!pdf_is_stream(ctx, metadata))
		return 0;
	fz_var(packet);
	fz_try(ctx)
	{
		const char *at;
		packet = pdf_load_stream(ctx, metadata);
		at = strstr(fz_string_from_buffer(ctx, packet), "pdfaid:part");
		if (at != NULL)
		{
			at += strlen("pdfaid:part");
			at += strspn(at, " \t\r\n=>\"'");
			found = at[0] == '1' && (at[1] < '0' || at[1] > '9');
		}
	}
	fz_always(ctx)
		fz_drop_buffer(ctx, packet);
	fz_catch(ctx)
		// Metadata that cannot be read says nothing.
		fz_ignore_error(ctx);
	return found;
}

// Which characters the font file has, a bit for each: PDF/A-1 asks for it, and later versions of PDF no longer know it.
static void put_characters(fz_context *ctx, pdf_document *doc, pdf_obj *descriptor, fz_buffer *file, font_file_kind kind, const int *gids, int len)
{
	fz_buffer *bits = NULL;
	fz_font *cut = NULL;

	fz_var(bits);
	fz_var(cut);
	fz_try(ctx)
	{
		int i, count = gids[len - 1] + 1;
		if (kind == TRUETYPE_FILE)
		{
			cut = fz_new_font_from_buffer(ctx, NULL, file, 0, 0);
			count = fz_maxi(count, cut->glyph_count);
		}
		bits = fz_new_buffer(ctx, count / 8 + 1);
		memset(bits->data, 0, count / 8 + 1);
		bits->len = count / 8 + 1;
		// There is always one for what is missing.
		bits->data[0] |= 0x80;
		for (i = 0; i < len; i++)
			bits->data[gids[i] / 8] |= 0x80 >> gids[i] % 8;
		// Letters are made of others, such as accents, which are there under their own numbers.
		for (i = 0; cut != NULL && i < cut->glyph_count; i++)
		{
			fz_ft_lock(ctx);
			if (!FT_Load_Glyph(cut->ft_face, i, FT_LOAD_NO_SCALE) && ((FT_Face)cut->ft_face)->glyph->outline.n_points > 0)
				bits->data[i / 8] |= 0x80 >> i % 8;
			fz_ft_unlock(ctx);
		}
		pdf_dict_puts_drop(ctx, descriptor, "CIDSet", add_packed(ctx, doc, bits, pdf_new_dict(ctx, doc, 2)));
	}
	fz_always(ctx)
	{
		fz_drop_font(ctx, cut);
		fz_drop_buffer(ctx, bits);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void put_descriptor(fz_context *ctx, pdf_document *doc, pdf_obj *owner, fz_font *font, const char *name, fz_buffer *file, font_file_kind kind, const int *gids, int len)
{
	FT_Face face = font->ft_face;
	pdf_obj *descriptor = pdf_add_new_dict(ctx, doc, 11);

	fz_try(ctx)
	{
		const fz_font_flags_t *flags = fz_font_flags(font);
		TT_OS2 *os2;
		pdf_obj *dict;
		int cap_height;

		fz_ft_lock(ctx);
		os2 = FT_Get_Sfnt_Table(face, FT_SFNT_OS2);
		cap_height = os2 != NULL && os2->version >= 2 && os2->sCapHeight > 0 ? os2->sCapHeight : face->ascender;
		fz_ft_unlock(ctx);
		pdf_dict_put(ctx, descriptor, PDF_NAME(Type), PDF_NAME(FontDescriptor));
		pdf_dict_put_name(ctx, descriptor, PDF_NAME(FontName), name);
		pdf_dict_put_int(ctx, descriptor, PDF_NAME(Flags), PDF_FD_NONSYMBOLIC | (flags->is_mono ? PDF_FD_FIXED_PITCH : 0) |
			(flags->is_serif ? PDF_FD_SERIF : 0) | (flags->is_italic ? PDF_FD_ITALIC : 0));
		pdf_dict_put_rect(ctx, descriptor, PDF_NAME(FontBBox), fz_make_rect(per_thousand(face, face->bbox.xMin),
			per_thousand(face, face->bbox.yMin), per_thousand(face, face->bbox.xMax), per_thousand(face, face->bbox.yMax)));
		pdf_dict_put_int(ctx, descriptor, PDF_NAME(ItalicAngle), flags->is_italic ? -12 : 0);
		pdf_dict_put_int(ctx, descriptor, PDF_NAME(Ascent), per_thousand(face, face->ascender));
		pdf_dict_put_int(ctx, descriptor, PDF_NAME(Descent), per_thousand(face, face->descender));
		pdf_dict_put_int(ctx, descriptor, PDF_NAME(CapHeight), per_thousand(face, cap_height));
		pdf_dict_put_int(ctx, descriptor, PDF_NAME(StemV), flags->is_bold ? 140 : 80);

		dict = pdf_new_dict(ctx, doc, 4);
		if (kind == TRUETYPE_FILE)
			pdf_dict_put_int(ctx, dict, PDF_NAME(Length1), file->len);
		else
			pdf_dict_put(ctx, dict, PDF_NAME(Subtype), PDF_NAME(CIDFontType0C));
		pdf_dict_put_drop(ctx, descriptor, kind == TRUETYPE_FILE ? PDF_NAME(FontFile2) : PDF_NAME(FontFile3),
			add_packed(ctx, doc, file, dict));
		if (is_first_archive_part(ctx, doc))
			put_characters(ctx, doc, descriptor, file, kind, gids, len);
		pdf_dict_put(ctx, owner, PDF_NAME(FontDescriptor), descriptor);
	}
	fz_always(ctx)
		pdf_drop_obj(ctx, descriptor);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

static void put_widths(fz_context *ctx, pdf_document *doc, pdf_obj *owner, fz_font *font, const int *gids, int len)
{
	pdf_obj *widths = pdf_dict_put_array(ctx, owner, PDF_NAME(W), 2 * len);
	pdf_obj *run = NULL;
	int i;

	for (i = 0; i < len; i++)
	{
		if (run == NULL || gids[i] != gids[i - 1] + 1)
		{
			pdf_array_push_int(ctx, widths, gids[i]);
			run = pdf_array_push_array(ctx, widths, 8);
		}
		pdf_array_push_real(ctx, run, fz_advance_glyph(ctx, font, gids[i], 0) * 1000);
	}
}

// The font's own name for PostScript, after a tag that says it was cut, made of key as each cut needs another.
static void name_cut_font(fz_context *ctx, fz_font *font, const unsigned char *key, char *name, size_t size)
{
	const char *own;
	char *at;
	int i;

	for (i = 0; i < 6; i++)
		name[i] = 'A' + key[i] % 26;
	name[6] = '+';
	fz_ft_lock(ctx);
	own = FT_Get_Postscript_Name(font->ft_face);
	fz_strlcpy(name + 7, own != NULL && *own ? own : font->name, size - 7);
	fz_ft_unlock(ctx);
	for (at = name + 7; *at; at++)
		if (*at <= ' ' || *at > '~')
			*at = '-';
}

static pdf_obj *write_font(fz_context *ctx, pdf_document *doc, const text_letters *letters, const font_letters *fonts, const int *gids, int len, fz_buffer *file, font_file_kind kind, const unsigned char *key)
{
	fz_font *font = fonts->font;
	pdf_obj *written = pdf_add_new_dict(ctx, doc, 6);
	pdf_obj *descendant = NULL;
	char name[128];

	fz_var(descendant);
	fz_try(ctx)
	{
		pdf_obj *info, *list;

		name_cut_font(ctx, font, key, name, sizeof name);
		descendant = pdf_add_new_dict(ctx, doc, 8);
		pdf_dict_put(ctx, descendant, PDF_NAME(Type), PDF_NAME(Font));
		pdf_dict_put(ctx, descendant, PDF_NAME(Subtype), kind == TRUETYPE_FILE ? PDF_NAME(CIDFontType2) : PDF_NAME(CIDFontType0));
		pdf_dict_put_name(ctx, descendant, PDF_NAME(BaseFont), name);
		info = pdf_dict_put_dict(ctx, descendant, PDF_NAME(CIDSystemInfo), 3);
		pdf_dict_put_string(ctx, info, PDF_NAME(Registry), "Adobe", 5);
		pdf_dict_put_string(ctx, info, PDF_NAME(Ordering), "Identity", 8);
		pdf_dict_put_int(ctx, info, PDF_NAME(Supplement), 0);
		if (kind == TRUETYPE_FILE)
			pdf_dict_put(ctx, descendant, PDF_NAME(CIDToGIDMap), PDF_NAME(Identity));
		put_descriptor(ctx, doc, descendant, font, name, file, kind, gids, len);
		put_widths(ctx, doc, descendant, font, gids, len);

		pdf_dict_put(ctx, written, PDF_NAME(Type), PDF_NAME(Font));
		pdf_dict_put(ctx, written, PDF_NAME(Subtype), PDF_NAME(Type0));
		pdf_dict_put_name(ctx, written, PDF_NAME(BaseFont), name);
		pdf_dict_put(ctx, written, PDF_NAME(Encoding), PDF_NAME(Identity_H));
		list = pdf_dict_put_array(ctx, written, PDF_NAME(DescendantFonts), 1);
		pdf_array_push(ctx, list, descendant);
		pdf_dict_put_drop(ctx, written, PDF_NAME(ToUnicode), add_meanings(ctx, doc, letters, fonts, gids, len));
	}
	fz_always(ctx)
		pdf_drop_obj(ctx, descendant);
	fz_catch(ctx)
	{
		pdf_drop_obj(ctx, written);
		fz_rethrow(ctx);
	}
	return written;
}

// What tells apart the fonts written: the font, the glyphs used, and what they stand for.
static void sum_letters(const text_letters *letters, const font_letters *fonts, const int *gids, int len, unsigned char *key)
{
	fz_md5 sum;
	int i;

	fz_md5_init(&sum);
	fz_md5_update(&sum, key, 16);
	for (i = 0; i < len; i++)
	{
		const glyph_text *text = &fonts->texts[gids[i]];
		fz_md5_update(&sum, (const unsigned char *)&gids[i], sizeof gids[i]);
		if (text->len > 0)
			fz_md5_update(&sum, (const unsigned char *)&letters->characters[text->at], text->len * sizeof(int));
	}
	fz_md5_final(&sum, key);
}

// Whether the font's maker lets it only be embedded whole.
static int stays_whole(fz_context *ctx, fz_font *font)
{
	const TT_OS2 *os2;
	int whole;

	fz_ft_lock(ctx);
	os2 = FT_Get_Sfnt_Table(font->ft_face, FT_SFNT_OS2);
	whole = os2 != NULL && (os2->fsType & FT_FSTYPE_NO_SUBSETTING);
	fz_ft_unlock(ctx);
	return whole;
}

pdf_obj *add_cut_font(fz_context *ctx, pdf_document *doc, fz_font *font, text_letters *letters)
{
	const font_letters *fonts = find_letters(letters, font);
	pdf_font_resource_key key;
	fz_buffer *file = NULL;
	pdf_obj *written = NULL, *made = NULL;
	int *gids = NULL;

	if (fonts == NULL || fonts->glyphs == 0 || font->buffer == NULL || font->ft_face == NULL || font->flags.ft_substitute || stays_whole(ctx, font))
		return NULL;
	fz_var(file);
	fz_var(written);
	fz_var(made);
	fz_var(gids);
	fz_try(ctx)
	{
		font_file_kind kind = NO_FILE;
		int i, len = 0;

		gids = fz_malloc_array(ctx, fonts->glyphs, int);
		for (i = 0; i < fonts->glyphs; i++)
			// The first is what readers show for a letter the font does not have.
			if (i == 0 || fonts->texts[i].used)
				gids[len++] = i;
		// This makes MuPDF's table of fonts, and key for font itself.
		pdf_drop_obj(ctx, pdf_find_font_resource(ctx, doc, CUT_FONT_RESOURCE, 0, font, &key));
		sum_letters(letters, fonts, gids, len, key.digest);
		written = pdf_keep_obj(ctx, fz_hash_find(ctx, doc->resources.fonts, &key));
		if (written == NULL)
		{
			file = cut_file(ctx, font, gids, len, &kind);
			if (file != NULL)
			{
				made = write_font(ctx, doc, letters, fonts, gids, len, file, kind, key.digest);
				written = pdf_insert_font_resource(ctx, doc, &key, made);
			}
		}
	}
	fz_always(ctx)
	{
		fz_free(ctx, gids);
		fz_drop_buffer(ctx, file);
		pdf_drop_obj(ctx, made);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return written;
}

// The names --wrap gives the functions and their replacements.
pdf_obj *__real_pdf_add_cid_font(fz_context *ctx, pdf_document *doc, fz_font *font);
pdf_obj *__wrap_pdf_add_cid_font(fz_context *ctx, pdf_document *doc, fz_font *font);
void __real_pdf_set_annot_appearance_from_display_list(fz_context *ctx, pdf_annot *annot, const char *appearance, const char *state, fz_matrix ctm, fz_display_list *list);
void __wrap_pdf_set_annot_appearance_from_display_list(fz_context *ctx, pdf_annot *annot, const char *appearance, const char *state, fz_matrix ctm, fz_display_list *list);
fz_device *__real_pdf_page_write(fz_context *ctx, pdf_document *doc, fz_rect mediabox, pdf_obj **presources, fz_buffer **pcontents);
fz_device *__wrap_pdf_page_write(fz_context *ctx, pdf_document *doc, fz_rect mediabox, pdf_obj **presources, fz_buffer **pcontents);
void __real_fz_draw_story(fz_context *ctx, fz_story *story, fz_device *dev, fz_matrix ctm);
void __wrap_fz_draw_story(fz_context *ctx, fz_story *story, fz_device *dev, fz_matrix ctm);

pdf_obj *__wrap_pdf_add_cid_font(fz_context *ctx, pdf_document *doc, fz_font *font)
{
	pdf_obj *cut = letters_drawn != NULL ? add_cut_font(ctx, doc, font, letters_drawn) : NULL;

	return cut != NULL ? cut : __real_pdf_add_cid_font(ctx, doc, font);
}

static text_letters *letters_in(fz_context *ctx, fz_display_list *list)
{
	text_letters *letters = new_text_letters(ctx);
	fz_device *dev = NULL;

	fz_var(dev);
	fz_try(ctx)
	{
		dev = new_letter_device(ctx, letters);
		fz_run_display_list(ctx, list, dev, fz_identity, fz_infinite_rect, NULL);
		fz_close_device(ctx, dev);
	}
	fz_always(ctx)
		fz_drop_device(ctx, dev);
	fz_catch(ctx)
	{
		drop_text_letters(ctx, letters);
		fz_rethrow(ctx);
	}
	return letters;
}

void __wrap_pdf_set_annot_appearance_from_display_list(fz_context *ctx, pdf_annot *annot, const char *appearance, const char *state, fz_matrix ctm, fz_display_list *list)
{
	text_letters *before = letters_drawn;
	text_letters *letters = letters_in(ctx, list);

	fz_try(ctx)
	{
		letters_drawn = letters;
		__real_pdf_set_annot_appearance_from_display_list(ctx, annot, appearance, state, ctm, list);
	}
	fz_always(ctx)
	{
		letters_drawn = before;
		drop_text_letters(ctx, letters);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}

fz_device *__wrap_pdf_page_write(fz_context *ctx, pdf_document *doc, fz_rect mediabox, pdf_obj **presources, fz_buffer **pcontents)
{
	rich_text_device = __real_pdf_page_write(ctx, doc, mediabox, presources, pcontents);
	return rich_text_device;
}

// Text laid out can be drawn only once, so it is recorded, and what was recorded gone through for its letters first.
void __wrap_fz_draw_story(fz_context *ctx, fz_story *story, fz_device *target, fz_matrix ctm)
{
	text_letters *before = letters_drawn;
	text_letters *letters = NULL;
	fz_display_list *list = NULL;
	fz_device *dev = NULL;

	if (target == NULL || target != rich_text_device)
	{
		__real_fz_draw_story(ctx, story, target, ctm);
		return;
	}
	rich_text_device = NULL;
	fz_var(letters);
	fz_var(list);
	fz_var(dev);
	fz_try(ctx)
	{
		list = fz_new_display_list(ctx, fz_infinite_rect);
		dev = fz_new_list_device(ctx, list);
		__real_fz_draw_story(ctx, story, dev, ctm);
		fz_close_device(ctx, dev);
		letters = letters_in(ctx, list);
		letters_drawn = letters;
		fz_run_display_list(ctx, list, target, fz_identity, fz_infinite_rect, NULL);
	}
	fz_always(ctx)
	{
		letters_drawn = before;
		fz_drop_device(ctx, dev);
		fz_drop_display_list(ctx, list);
		drop_text_letters(ctx, letters);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
}
