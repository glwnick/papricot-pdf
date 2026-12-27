// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Encodes the pictures of a document anew: smaller (docs/adr/0076-compressing.md), or without what lies under marks
// (docs/adr/0080-redaction.md).
//
// MuPDF has pdf_rewrite_images for that, which is not used: it converts colors, writes the content of every page again, and
// leaves soft masks as they are. Here a picture's own samples are encoded, whatever their colors mean, and nothing else of the
// document changes. They are read row by row, so a large scan takes little memory.

#include "compressing.h"
#include "redacting.h"

#include <limits.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

// The most samples a JPEG is made of, which are all in memory while it is, several times over.
#define MAX_JPEG_SAMPLES (48 << 20)
// The most pixels a JPEG 2000 picture is read with, for the same reason.
#define MAX_JPX_PIXELS (24 << 20)
// JPEG allows no more in either direction.
#define MAX_JPEG_SIDE 65500
// Pictures with fewer pixels in one direction are icons, lines and gradients, which a JPEG would blur.
#define MIN_JPEG_SIDE 32
// The quality of a JPEG that is coded once more only because part of it goes: what stays is to look the same.
#define STRUCK_QUALITY 95
// How much of a pixel a mark must cover to take it.
#define COVERED_SHARE 0.25
// Pixels wider or higher than this many points are looked at more closely: at this many places in each direction.
#define COARSE_PIXEL 2
#define SIGHTS 8
// Above this many bytes of samples, the most thorough compression takes too long for what it brings.
#define MAX_THOROUGH_BYTES (1 << 20)
// So little is not worth the time to save some of it.
#define MIN_LENGTH 512
// The most a picture in two colors may take as a whole, which coding it as a fax does needs twice.
#define MAX_FAX_BYTES (64 << 20)
// Of so many rows, only the first few show which way of packing is best.
#define SAMPLED_EVERY 128
#define SAMPLED_ROWS 16

enum coding
{
	// Samples packed without loss.
	CODING_EXACT,
	// Those of a scan in two colors, packed as well as they can be.
	CODING_FAX,
	CODING_JPEG,
	CODING_JPX,
	// Bilevel ones no smaller otherwise, and what this file knows nothing of.
	CODING_OTHER,
};

typedef struct
{
	pdf_document *doc;
	pdf_obj *dict;
	enum coding coding;
	int w, h;
	// Samples for each pixel, and bits for each sample.
	int n, bpc;
	int row_bytes;
	// The samples are tones a JPEG can hold, not numbers of colors or the like.
	int tones;
	size_t length;
	// A JPEG 2000 picture, which can only be read as a whole.
	fz_pixmap *pixmap;
	// The object the new samples go to: the picture itself, or a copy of it.
	pdf_obj *target;
	// What is taken out of it, in pixels from its top left.
	const area *holes;
	int hole_len;
	// Its pixels are shown so large that one can be seen beside a mark that covers a good part of it.
	int is_coarse;
} picture;

// The rows of a picture, one after the other.
typedef struct
{
	const picture *pic;
	fz_stream *stream;
	int next;
	// The row before, and the parts of this one that are taken out, two numbers for each.
	unsigned char *above;
	int *gaps;
} row_reader;

// The parameters of the last filter.
static pdf_obj *last_parms(fz_context *ctx, pdf_obj *dict)
{
	pdf_obj *parms = pdf_dict_get(ctx, dict, PDF_NAME(DecodeParms));

	return pdf_is_array(ctx, parms) ? pdf_array_get(ctx, parms, pdf_array_len(ctx, parms) - 1) : parms;
}

static enum coding coding_of(fz_context *ctx, pdf_obj *dict)
{
	pdf_obj *filter = pdf_dict_get(ctx, dict, PDF_NAME(Filter));
	int i, n = pdf_is_array(ctx, filter) ? pdf_array_len(ctx, filter) : filter ? 1 : 0;
	enum coding coding = CODING_EXACT;

	for (i = 0; i < n; i++)
	{
		const char *name = pdf_to_name(ctx, pdf_is_array(ctx, filter) ? pdf_array_get(ctx, filter, i) : filter);
		// Anything after a picture's own coding makes no sense.
		if (coding != CODING_EXACT)
			return CODING_OTHER;
		if (!strcmp(name, "DCTDecode") || !strcmp(name, "DCT"))
			coding = CODING_JPEG;
		else if (!strcmp(name, "JPXDecode"))
			coding = CODING_JPX;
		else if (!strcmp(name, "CCITTFaxDecode") || !strcmp(name, "CCF"))
			coding = pdf_dict_get_int(ctx, last_parms(ctx, dict), PDF_NAME(K)) < 0 ? CODING_FAX : CODING_EXACT;
		else if (strcmp(name, "FlateDecode") && strcmp(name, "Fl") && strcmp(name, "LZWDecode") && strcmp(name, "LZW") &&
			strcmp(name, "RunLengthDecode") && strcmp(name, "RL") && strcmp(name, "ASCII85Decode") && strcmp(name, "A85") &&
			strcmp(name, "ASCIIHexDecode") && strcmp(name, "AHx"))
			return CODING_OTHER;
	}
	return coding;
}

// Whether each sample of cs is an amount of light or ink on its own, so that ones close to each other look alike.
static int has_tones(fz_context *ctx, fz_colorspace *cs)
{
	switch (fz_colorspace_type(ctx, cs))
	{
	case FZ_COLORSPACE_GRAY:
	case FZ_COLORSPACE_RGB:
	case FZ_COLORSPACE_CMYK:
		return 1;
	case FZ_COLORSPACE_SEPARATION:
		return fz_colorspace_n(ctx, cs) == 1;
	default:
		return 0;
	}
}

// Whether a JPEG is what the dictionary says it is: readers go by its own header, and MuPDF by the dictionary.
static int is_as_described(fz_context *ctx, const picture *pic, int num)
{
	fz_compressed_buffer *data = pdf_load_compressed_stream(ctx, pic->doc, num, SIZE_MAX);
	const unsigned char *bytes = data->buffer->data;
	size_t at = 2, len = data->buffer->len;
	int same = 0;

	while (at + 10 <= len && bytes[at] == 0xFF)
	{
		int marker = bytes[at + 1];
		// Fill bytes.
		if (marker == 0xFF)
		{
			at++;
			continue;
		}
		// The start of a frame, which are all of C0 to CF but for the tables among them.
		if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC)
		{
			const unsigned char *frame = bytes + at + 4;
			same = frame[0] == 8 && (frame[1] << 8 | frame[2]) == pic->h && (frame[3] << 8 | frame[4]) == pic->w && frame[5] == pic->n;
			break;
		}
		at += 2 + (bytes[at + 2] << 8 | bytes[at + 3]);
	}
	fz_drop_compressed_buffer(ctx, data);
	return same;
}

static void read_jpx(fz_context *ctx, picture *pic, fz_colorspace *cs)
{
	fz_buffer *data;

	// Its transparency is in it, or it is a mask of numbers.
	if (pdf_dict_get_int(ctx, pic->dict, PDF_NAME(SMaskInData)) || (int64_t)pic->w * pic->h > MAX_JPX_PIXELS)
		return;
	data = pdf_load_stream(ctx, pic->dict);
	fz_try(ctx)
		pic->pixmap = fz_load_jpx(ctx, data->data, data->len, cs);
	fz_always(ctx)
		fz_drop_buffer(ctx, data);
	fz_catch(ctx)
		fz_rethrow(ctx);
	pic->w = pic->pixmap->w;
	pic->h = pic->pixmap->h;
	pic->n = pic->pixmap->n;
	pic->bpc = 8;
	pic->tones = !pic->pixmap->alpha && !pic->pixmap->s && has_tones(ctx, pic->pixmap->colorspace) &&
		(cs ? pic->pixmap->colorspace == cs : fz_colorspace_is_device(ctx, pic->pixmap->colorspace));
}

// Reads what the dictionary says; returns 0 if the picture has to stay as it is.
static int describe(fz_context *ctx, picture *pic, int num)
{
	pdf_obj *obj;
	fz_colorspace *cs = NULL;
	int is_mask, usable = 1;
	int64_t bits;

	if (!pdf_is_stream(ctx, pic->dict))
		return 0;
	pic->coding = coding_of(ctx, pic->dict);
	pic->w = pdf_dict_get_int(ctx, pic->dict, PDF_NAME(Width));
	pic->h = pdf_dict_get_int(ctx, pic->dict, PDF_NAME(Height));
	pic->bpc = pdf_dict_get_int(ctx, pic->dict, PDF_NAME(BitsPerComponent));
	pic->length = pdf_dict_get_int64(ctx, pic->dict, PDF_NAME(Length));
	pic->n = 1;
	is_mask = pdf_dict_get_bool(ctx, pic->dict, PDF_NAME(ImageMask));
	if (is_mask)
		pic->bpc = 1;
	if ((pic->coding == CODING_OTHER && !pic->hole_len) || pic->w <= 0 || pic->h <= 0 || pdf_dict_get(ctx, pic->dict, PDF_NAME(F)))
		return 0;
	obj = pdf_dict_get(ctx, pic->dict, PDF_NAME(ColorSpace));

	fz_var(cs);
	fz_try(ctx)
	{
		if (obj && !is_mask)
			cs = pdf_load_colorspace(ctx, obj);
		if (pic->coding == CODING_JPX)
		{
			if (!is_mask && (!cs || has_tones(ctx, cs)))
				read_jpx(ctx, pic, cs);
			usable = pic->tones;
		}
		else
		{
			if (cs)
				pic->n = fz_colorspace_n(ctx, cs);
			if (pic->coding == CODING_JPEG)
				pic->bpc = 8;
			// Without a color space, these numbers mean nothing.
			usable = cs || is_mask;
			pic->tones = cs && has_tones(ctx, cs) && (pic->bpc == 8 || pic->bpc == 16);
			if (pic->coding == CODING_JPEG && pic->tones)
				pic->tones = is_as_described(ctx, pic, num);
		}
	}
	fz_always(ctx)
		fz_drop_colorspace(ctx, cs);
	fz_catch(ctx)
		fz_rethrow(ctx);

	if (pic->bpc != 1 && pic->bpc != 2 && pic->bpc != 4 && pic->bpc != 8 && pic->bpc != 16)
		return 0;
	// Colors that stand for nothing at all must stay the very same.
	if (pdf_is_array(ctx, pdf_dict_get(ctx, pic->dict, PDF_NAME(Mask))))
		pic->tones = 0;
	// Colors mixed with those behind them, sample for sample.
	if (pdf_dict_get(ctx, pic->dict, PDF_NAME(Matte)) ||
		pdf_dict_get(ctx, pdf_dict_get(ctx, pic->dict, PDF_NAME(SMask)), PDF_NAME(Matte)))
		pic->tones = 0;
	bits = (int64_t)pic->w * pic->n * pic->bpc;
	if (bits > INT_MAX - 7)
		return 0;
	pic->row_bytes = (int)((bits + 7) / 8);
	return usable;
}

static void open_rows(fz_context *ctx, row_reader *rows, const picture *pic)
{
	memset(rows, 0, sizeof *rows);
	rows->pic = pic;
	if (pic->hole_len)
	{
		rows->above = fz_calloc(ctx, 1, pic->row_bytes);
		rows->gaps = fz_malloc_array(ctx, 2 * (size_t)pic->hole_len, int);
	}
	if (!pic->pixmap)
		rows->stream = pdf_open_stream(ctx, pic->dict);
}

// Finds from which pixel to which the hole takes part of row y; returns 0 if it takes nothing. A pixel goes if a quarter of it is
// covered: what more of it shows beside the mark tells its color anyway, and it may be a large one, but where marks touch
// each other, one of them has to take it.
static int find_gap(const area *hole, int y, int width, int *gap)
{
	double top = fmax(y, hole->box.y0), bottom = fmin(y + 1, hole->box.y1), left = INFINITY, right = -INFINITY, least;
	int i, j;

	if (bottom - top < COVERED_SHARE)
		return 0;
	for (i = 0; i < 4; i++)
	{
		fz_point p = hole->corners[i], q = hole->corners[(i + 1) % 4];
		double levels[2] = { top, bottom };
		if (p.y >= top && p.y <= bottom)
		{
			left = fmin(left, p.x);
			right = fmax(right, p.x);
		}
		for (j = 0; j < 2; j++)
			if ((p.y < levels[j]) != (q.y < levels[j]))
			{
				double x = p.x + (levels[j] - p.y) / ((double)q.y - p.y) * ((double)q.x - p.x);
				left = fmin(left, x);
				right = fmax(right, x);
			}
	}
	// How much of a pixel's width has to be covered.
	least = COVERED_SHARE / (bottom - top);
	left = fmax(left, 0);
	right = fmin(right, width);
	if (!(right - left >= least))
		return 0;
	gap[0] = (int)floor(left);
	gap[1] = (int)ceil(right);
	if (fmin(gap[0] + 1, right) - left < least)
		gap[0]++;
	if (right - fmax(gap[1] - 1, left) < least)
		gap[1]--;
	return gap[0] < gap[1];
}

static int compare_gaps(const void *one, const void *other)
{
	return ((const int *)one)[0] - ((const int *)other)[0];
}

// Gives the pixel at to what the one at from has.
static void copy_pixel(const picture *pic, unsigned char *row, int to, const unsigned char *source, int from)
{
	int bits = pic->n * pic->bpc, i;

	if (bits % 8 == 0)
	{
		memmove(row + (size_t)to * (bits / 8), source + (size_t)from * (bits / 8), bits / 8);
		return;
	}
	for (i = 0; i < bits; i++)
	{
		size_t at = (size_t)to * bits + i, source_at = (size_t)from * bits + i;
		int bit = source[source_at >> 3] >> (7 - (source_at & 7)) & 1;
		row[at >> 3] = (row[at >> 3] & ~(1 << (7 - (at & 7)))) | bit << (7 - (at & 7));
	}
}

static int is_in_hole(const picture *pic, float x, float y)
{
	fz_quad point = fz_make_quad(x, y, x, y, x, y, x, y);
	int i;

	for (i = 0; i < pic->hole_len; i++)
		if (areas_meet(&pic->holes[i], &point))
			return 1;
	return 0;
}

// Whether next to nothing of the pixel can be seen beside the holes.
static int is_out_of_sight(const picture *pic, int x, int y)
{
	int i, seen = 0;

	for (i = 0; i < SIGHTS * SIGHTS && seen <= SIGHTS; i++)
		seen += !is_in_hole(pic, x + (i % SIGHTS + 0.5f) / SIGHTS, y + (i / SIGHTS + 0.5f) / SIGHTS);
	return seen <= SIGHTS;
}

// Takes the holes out of the row. What is beside a gap goes on over it, so nothing stands out where part of a pixel still
// shows; a gap from end to end looks like the row above.
static void strike_row(row_reader *rows, unsigned char *row)
{
	const picture *pic = rows->pic;
	int *gaps = rows->gaps;
	int i, x, count = 0, merged = 0;

	for (i = 0; i < pic->hole_len; i++)
		count += find_gap(&pic->holes[i], rows->next, pic->w, &gaps[2 * count]);
	qsort(gaps, count, 2 * sizeof *gaps, compare_gaps);
	for (i = 0; i < count; i++)
	{
		if (merged && gaps[2 * i] <= gaps[2 * merged - 1])
			gaps[2 * merged - 1] = fz_maxi(gaps[2 * merged - 1], gaps[2 * i + 1]);
		else
		{
			gaps[2 * merged] = gaps[2 * i];
			gaps[2 * merged + 1] = gaps[2 * i + 1];
			merged++;
		}
	}
	for (i = 0; i < merged; i++)
	{
		int from = gaps[2 * i], to = gaps[2 * i + 1];
		for (x = from; x < to; x++)
		{
			if (pic->is_coarse && !is_out_of_sight(pic, x, rows->next))
				continue;
			if (from > 0)
				copy_pixel(pic, row, x, row, from - 1);
			else if (to < pic->w)
				copy_pixel(pic, row, x, row, to);
			else
				copy_pixel(pic, row, x, rows->above, x);
		}
	}
	memcpy(rows->above, row, pic->row_bytes);
}

static void read_row(fz_context *ctx, row_reader *rows, unsigned char *row)
{
	const picture *pic = rows->pic;
	size_t len;

	if (pic->pixmap)
		memcpy(row, pic->pixmap->samples + (size_t)rows->next * pic->pixmap->stride, pic->row_bytes);
	else if ((len = fz_read(ctx, rows->stream, row, pic->row_bytes)) < (size_t)pic->row_bytes)
	{
		// Readers make up what is missing in different ways, so such a picture stays as it is, unless that is no choice.
		if (!pic->hole_len)
			fz_throw(ctx, FZ_ERROR_FORMAT, "a picture is cut off");
		memset(row + len, 0, pic->row_bytes - len);
	}
	if (pic->hole_len)
		strike_row(rows, row);
	rows->next++;
}

static void close_rows(fz_context *ctx, row_reader *rows)
{
	fz_drop_stream(ctx, rows->stream);
	fz_free(ctx, rows->above);
	fz_free(ctx, rows->gaps);
	rows->stream = NULL;
	rows->above = NULL;
	rows->gaps = NULL;
}

static int paeth(int left, int up, int corner)
{
	int guess = left + up - corner;
	int a = abs(guess - left), b = abs(guess - up), c = abs(guess - corner);

	return a <= b && a <= c ? left : b <= c ? up : corner;
}

// Writes row as what differs from what is left of it and above it, in the way of PNG's five that leaves least.
static void write_predicted(fz_context *ctx, fz_output *out, const unsigned char *row, const unsigned char *above, unsigned char *work, int len, int step)
{
	unsigned int least = UINT_MAX;
	int kind, i, best = 0;

	for (kind = 0; kind < 5; kind++)
	{
		unsigned char *to = work + (size_t)kind * (len + 1);
		unsigned int sum = 0;
		*to++ = kind;
		for (i = 0; i < len; i++)
		{
			int left = i >= step ? row[i - step] : 0;
			int up = above[i];
			int corner = i >= step ? above[i - step] : 0;
			int guess = kind == 0 ? 0 : kind == 1 ? left : kind == 2 ? up : kind == 3 ? (left + up) / 2 : paeth(left, up, corner);
			to[i] = row[i] - guess;
			sum += abs((signed char)to[i]);
		}
		if (sum < least)
		{
			least = sum;
			best = kind;
		}
	}
	fz_write_data(ctx, out, work + (size_t)best * (len + 1), len + 1);
}

// Packs the samples as they are; NULL once that takes more than limit bytes. Only some rows if sampled.
static fz_buffer *pack(fz_context *ctx, const picture *pic, int predicted, int sampled, size_t limit)
{
	fz_buffer *buf = NULL;
	fz_output *chain = NULL, *out = NULL;
	unsigned char *rows = NULL, *work = NULL;
	row_reader reader = { 0 };
	size_t size = (size_t)pic->row_bytes * pic->h;
	int y, fits = 1;

	fz_var(buf);
	fz_var(chain);
	fz_var(out);
	fz_var(rows);
	fz_var(work);
	fz_var(reader);
	fz_try(ctx)
	{
		unsigned char *row, *above;
		buf = fz_new_buffer(ctx, fz_minz(limit, size / 4) + 64);
		chain = fz_new_output_with_buffer(ctx, buf);
		out = fz_new_deflate_output(ctx, chain, size > MAX_THOROUGH_BYTES ? 6 : 9, 0);
		rows = fz_calloc(ctx, 2, pic->row_bytes);
		if (predicted)
			work = fz_malloc_array(ctx, 5 * ((size_t)pic->row_bytes + 1), unsigned char);
		row = rows;
		above = rows + pic->row_bytes;
		open_rows(ctx, &reader, pic);
		for (y = 0; y < pic->h && fits; y++)
		{
			unsigned char *swap = row;
			read_row(ctx, &reader, row);
			if (!sampled || y % SAMPLED_EVERY < SAMPLED_ROWS)
			{
				if (predicted)
					write_predicted(ctx, out, row, above, work, pic->row_bytes, fz_maxi(1, pic->n * pic->bpc / 8));
				else
					fz_write_data(ctx, out, row, pic->row_bytes);
				fits = buf->len <= limit;
			}
			row = above;
			above = swap;
		}
		if (fits)
		{
			fz_close_output(ctx, out);
			fz_close_output(ctx, chain);
			fits = buf->len <= limit;
		}
	}
	fz_always(ctx)
	{
		close_rows(ctx, &reader);
		fz_drop_output(ctx, out);
		fz_drop_output(ctx, chain);
		fz_free(ctx, rows);
		fz_free(ctx, work);
	}
	fz_catch(ctx)
	{
		fz_drop_buffer(ctx, buf);
		fz_rethrow(ctx);
	}
	if (!fits)
	{
		fz_drop_buffer(ctx, buf);
		return NULL;
	}
	return buf;
}

// Whether packing differences beats packing the samples themselves.
static int is_better_predicted(fz_context *ctx, const picture *pic)
{
	fz_buffer *plain, *predicted = NULL;
	int better = 0;

	if (pic->bpc < 8 || !pic->tones)
		return 0;
	plain = pack(ctx, pic, 0, 1, SIZE_MAX);
	fz_try(ctx)
	{
		predicted = pack(ctx, pic, 1, 1, plain->len);
		better = predicted != NULL;
	}
	fz_always(ctx)
	{
		fz_drop_buffer(ctx, plain);
		fz_drop_buffer(ctx, predicted);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return better;
}

// Codes a picture of two colors as a fax does, which keeps every pixel. Sets whether ones are what the code calls black, which is
// zeros for MuPDF's coder.
static fz_buffer *pack_fax(fz_context *ctx, const picture *pic, int *ones_are_black)
{
	size_t size = (size_t)pic->row_bytes * pic->h, i;
	unsigned char *bits = fz_malloc(ctx, size);
	fz_buffer *same = NULL, *inverted = NULL;
	row_reader reader = { 0 };
	int y;

	fz_var(same);
	fz_var(inverted);
	fz_var(reader);
	fz_try(ctx)
	{
		open_rows(ctx, &reader, pic);
		for (y = 0; y < pic->h; y++)
			read_row(ctx, &reader, bits + (size_t)y * pic->row_bytes);
		same = fz_compress_ccitt_fax_g4(ctx, bits, pic->w, pic->h, pic->row_bytes);
		for (i = 0; i < size; i++)
			bits[i] = ~bits[i];
		inverted = fz_compress_ccitt_fax_g4(ctx, bits, pic->w, pic->h, pic->row_bytes);
		*ones_are_black = inverted->len < same->len;
	}
	fz_always(ctx)
	{
		close_rows(ctx, &reader);
		fz_free(ctx, bits);
	}
	fz_catch(ctx)
	{
		fz_drop_buffer(ctx, same);
		fz_drop_buffer(ctx, inverted);
		fz_rethrow(ctx);
	}
	fz_drop_buffer(ctx, *ones_are_black ? same : inverted);
	return *ones_are_black ? inverted : same;
}

// Adds a share of the samples in row, of 8 or 16 bits, to a row of width sums.
static void add_across(const picture *pic, const unsigned char *row, float *sums, int width)
{
	int n = pic->n, step = pic->bpc / 8, x, k, to = 0;
	double scale = (double)width / pic->w;

	memset(sums, 0, sizeof(float) * width * n);
	for (x = 0; x < pic->w; x++)
	{
		double end = (x + 1) * scale;
		// A pixel lies in one of the wider ones, or in two.
		float first = to + 1 < width && end > to + 1 ? (float)((to + 1 - x * scale) / scale) : 1;
		first = fz_clamp(first, 0, 1);
		for (k = 0; k < n; k++)
		{
			float sample = row[(x * n + k) * step];
			sums[to * n + k] += sample * first;
			if (first < 1)
				sums[(to + 1) * n + k] += sample * (1 - first);
		}
		if (to + 1 < width && end >= to + 1)
			to++;
	}
}

// The picture with width times height pixels, each the mean of those it covers.
static fz_pixmap *shrink(fz_context *ctx, const picture *pic, int width, int height)
{
	fz_colorspace *cs = pic->n == 1 ? fz_device_gray(ctx) : pic->n == 3 ? fz_device_rgb(ctx) : fz_device_cmyk(ctx);
	fz_pixmap *pix = fz_new_pixmap(ctx, cs, width, height, NULL, 0);
	unsigned char *row = NULL;
	float *across = NULL, *sums = NULL;
	row_reader reader = { 0 };
	int len = width * pic->n;
	// How much one sample of the picture counts in one of the smaller one.
	float share = (float)((double)width / pic->w * height / pic->h);
	double scale = (double)height / pic->h;
	int y, i, to = 0;

	fz_var(row);
	fz_var(across);
	fz_var(sums);
	fz_var(reader);
	fz_try(ctx)
	{
		row = fz_malloc(ctx, pic->row_bytes);
		across = fz_malloc_array(ctx, len, float);
		sums = fz_calloc(ctx, len, sizeof(float));
		open_rows(ctx, &reader, pic);
		for (y = 0; y < pic->h; y++)
		{
			double end = (y + 1) * scale;
			int is_last = y == pic->h - 1;
			int ends = is_last || (to + 1 < height && end >= to + 1);
			float first = to + 1 < height && end > to + 1 ? (float)((to + 1 - y * scale) / scale) : 1;
			first = fz_clamp(first, 0, 1);
			read_row(ctx, &reader, row);
			add_across(pic, row, across, width);
			for (i = 0; i < len; i++)
				sums[i] += across[i] * first;
			if (ends)
			{
				unsigned char *samples = pix->samples + (size_t)to * pix->stride;
				for (i = 0; i < len; i++)
				{
					samples[i] = (unsigned char)fz_clamp(sums[i] * share + 0.5f, 0, 255);
					sums[i] = across[i] * (1 - first);
				}
				to++;
			}
		}
	}
	fz_always(ctx)
	{
		close_rows(ctx, &reader);
		fz_free(ctx, row);
		fz_free(ctx, across);
		fz_free(ctx, sums);
	}
	fz_catch(ctx)
	{
		fz_drop_pixmap(ctx, pix);
		fz_rethrow(ctx);
	}
	return pix;
}

static fz_buffer *make_jpeg(fz_context *ctx, const picture *pic, int width, int height, int quality)
{
	fz_pixmap *pix = shrink(ctx, pic, width, height);
	fz_buffer *buf = NULL;
	fz_output *out = NULL;

	fz_var(buf);
	fz_var(out);
	fz_try(ctx)
	{
		buf = fz_new_buffer(ctx, (size_t)width * height * pic->n / 8 + 1024);
		out = fz_new_output_with_buffer(ctx, buf);
		fz_write_pixmap_as_jpeg(ctx, out, pix, quality, 0);
		fz_close_output(ctx, out);
	}
	fz_always(ctx)
	{
		fz_drop_output(ctx, out);
		fz_drop_pixmap(ctx, pix);
	}
	fz_catch(ctx)
	{
		fz_drop_buffer(ctx, buf);
		fz_rethrow(ctx);
	}
	return buf;
}

// Puts data in place of the picture; parms belongs to its filter, if any.
static void put_data(fz_context *ctx, const picture *pic, fz_buffer *data, pdf_obj *filter, pdf_obj *parms)
{
	pdf_update_stream(ctx, pic->doc, pic->target, data, 1);
	pdf_dict_put(ctx, pic->target, PDF_NAME(Filter), filter);
	pdf_dict_del(ctx, pic->target, PDF_NAME(DecodeParms));
	if (parms)
		pdf_dict_put(ctx, pic->target, PDF_NAME(DecodeParms), parms);
}

static void put_exact(fz_context *ctx, const picture *pic, fz_buffer *data, int predicted, int fax, int ones_are_black)
{
	pdf_obj *parms = NULL;

	fz_var(parms);
	fz_try(ctx)
	{
		if (predicted || fax)
		{
			parms = pdf_new_dict(ctx, pic->doc, 4);
			pdf_dict_put_int(ctx, parms, PDF_NAME(Columns), pic->w);
		}
		if (predicted)
		{
			pdf_dict_put_int(ctx, parms, PDF_NAME(Predictor), 15);
			pdf_dict_put_int(ctx, parms, PDF_NAME(Colors), pic->n);
			pdf_dict_put_int(ctx, parms, PDF_NAME(BitsPerComponent), pic->bpc);
		}
		if (fax)
		{
			pdf_dict_put_int(ctx, parms, PDF_NAME(K), -1);
			pdf_dict_put_int(ctx, parms, PDF_NAME(Rows), pic->h);
			if (ones_are_black)
				pdf_dict_put_bool(ctx, parms, PDF_NAME(BlackIs1), 1);
		}
		put_data(ctx, pic, data, fax ? PDF_NAME(CCITTFaxDecode) : PDF_NAME(FlateDecode), parms);
	}
	fz_always(ctx)
		pdf_drop_obj(ctx, parms);
	fz_catch(ctx)
		fz_rethrow(ctx);
}

// Packs the picture without loss into at most limit bytes and returns how many it took, or 0.
static size_t encode_exact(fz_context *ctx, const picture *pic, size_t limit, int replace)
{
	fz_buffer *data = NULL, *fax = NULL;
	int predicted = is_better_predicted(ctx, pic);
	int ones_are_black = 0;
	size_t len = 0;

	fz_var(data);
	fz_var(fax);
	fz_try(ctx)
	{
		if (pic->bpc == 1 && pic->n == 1 && (int64_t)pic->row_bytes * pic->h <= MAX_FAX_BYTES)
		{
			fax = pack_fax(ctx, pic, &ones_are_black);
			if (fax->len > limit)
			{
				fz_drop_buffer(ctx, fax);
				fax = NULL;
			}
		}
		data = pack(ctx, pic, predicted, 0, fax ? fax->len : limit);
		if (data || fax)
		{
			len = data ? data->len : fax->len;
			if (replace)
				put_exact(ctx, pic, data ? data : fax, predicted, !data, ones_are_black);
		}
	}
	fz_always(ctx)
	{
		fz_drop_buffer(ctx, data);
		fz_drop_buffer(ctx, fax);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return len;
}

// Says what the new samples are, in place of what the old ones were.
static void put_shape(fz_context *ctx, const picture *pic, int width, int height)
{
	pdf_dict_put_int(ctx, pic->target, PDF_NAME(Width), width);
	pdf_dict_put_int(ctx, pic->target, PDF_NAME(Height), height);
	pdf_dict_put_int(ctx, pic->target, PDF_NAME(BitsPerComponent), pic->bpc);
	if (pic->coding == CODING_JPX)
	{
		// What readers take from the picture itself, or do not look at, in JPEG 2000.
		pdf_dict_del(ctx, pic->target, PDF_NAME(SMaskInData));
		pdf_dict_del(ctx, pic->target, PDF_NAME(Decode));
		if (!pdf_dict_get(ctx, pic->target, PDF_NAME(ColorSpace)))
			pdf_dict_put(ctx, pic->target, PDF_NAME(ColorSpace),
				pic->n == 1 ? PDF_NAME(DeviceGray) : pic->n == 3 ? PDF_NAME(DeviceRGB) : PDF_NAME(DeviceCMYK));
	}
}

static void put_jpeg(fz_context *ctx, const picture *pic, fz_buffer *data, int width, int height)
{
	put_shape(ctx, pic, width, height);
	pdf_dict_put_int(ctx, pic->target, PDF_NAME(BitsPerComponent), 8);
	put_data(ctx, pic, data, PDF_NAME(DCTDecode), NULL);
}

static size_t encode(fz_context *ctx, const picture *pic, int width, int height, int quality, int replace)
{
	fz_buffer *jpeg = NULL;
	size_t len = 0, enough;

	width = fz_clampi(width, 1, pic->w);
	height = fz_clampi(height, 1, pic->h);
	if (quality <= 0 || !pic->tones || (pic->n != 1 && pic->n != 3 && pic->n != 4) ||
		pic->w < MIN_JPEG_SIDE || pic->h < MIN_JPEG_SIDE || width > MAX_JPEG_SIDE || height > MAX_JPEG_SIDE ||
		(int64_t)width * height * pic->n > MAX_JPEG_SAMPLES)
		return pic->coding == CODING_EXACT ? encode_exact(ctx, pic, pic->length - 1, replace) : 0;

	jpeg = make_jpeg(ctx, pic, width, height, quality);
	fz_try(ctx)
	{
		// A drawing or a screenshot packs well as it is, and would only lose its sharp edges.
		enough = jpeg->len + jpeg->len * 2 / 3;
		if (pic->coding == CODING_EXACT)
		{
			len = encode_exact(ctx, pic, fz_minz(pic->length - 1, enough), replace);
			if (!len && pic->length <= enough)
				len = SIZE_MAX;
		}
		if (len == SIZE_MAX)
			len = 0;
		// Coding it once more costs quality, so it has to be worth it.
		else if (!len && jpeg->len < pic->length - pic->length / 10)
		{
			len = jpeg->len;
			if (replace)
				put_jpeg(ctx, pic, jpeg, width, height);
		}
	}
	fz_always(ctx)
		fz_drop_buffer(ctx, jpeg);
	fz_catch(ctx)
		fz_rethrow(ctx);
	return len;
}

// Takes away what is around a picture's own coding, as text for the most part, which only makes it larger.
static size_t unwrap(fz_context *ctx, const picture *pic, int num, int replace)
{
	pdf_obj *filter = pdf_dict_get(ctx, pic->dict, PDF_NAME(Filter));
	int n = pdf_array_len(ctx, filter);
	pdf_obj *last = NULL, *parms = NULL;
	fz_compressed_buffer *data = NULL;
	size_t len = 0;

	// Samples packed twice come out as they were packed first only by unpacking them altogether.
	if (n < 2 || pic->coding == CODING_EXACT || pic->coding == CODING_OTHER)
		return 0;
	fz_var(last);
	fz_var(parms);
	fz_var(data);
	fz_try(ctx)
	{
		last = pdf_keep_obj(ctx, pdf_array_get(ctx, filter, n - 1));
		parms = pdf_keep_obj(ctx, last_parms(ctx, pic->dict));
		data = pdf_load_compressed_stream(ctx, pic->doc, num, SIZE_MAX);
		// It names what is left, unless it unpacked all.
		if (data->params.type != FZ_IMAGE_RAW && data->buffer->len < pic->length)
		{
			len = data->buffer->len;
			if (replace)
				put_data(ctx, pic, data->buffer, last, pdf_is_dict(ctx, parms) ? parms : NULL);
		}
	}
	fz_always(ctx)
	{
		fz_drop_compressed_buffer(ctx, data);
		pdf_drop_obj(ctx, last);
		pdf_drop_obj(ctx, parms);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return len;
}

size_t encode_picture(fz_context *ctx, pdf_document *doc, int num, int width, int height, int quality, int replace)
{
	picture pic = { 0 };
	size_t len = 0;

	fz_var(len);
	pic.doc = doc;
	pic.dict = pic.target = pdf_new_indirect(ctx, doc, num, 0);
	fz_try(ctx)
	{
		if (describe(ctx, &pic, num) && pic.length >= MIN_LENGTH)
			len = encode(ctx, &pic, width, height, quality, replace);
		if (!len && pic.length >= MIN_LENGTH)
			len = unwrap(ctx, &pic, num, replace);
	}
	fz_always(ctx)
	{
		fz_drop_pixmap(ctx, pic.pixmap);
		pdf_drop_obj(ctx, pic.dict);
	}
	fz_catch(ctx)
	{
		// One MuPDF cannot read stays as it is.
		fz_rethrow_if(ctx, FZ_ERROR_SYSTEM);
		fz_report_error(ctx);
		return 0;
	}
	return len;
}

/* Taking out what is marked. */

// What a picture says besides its samples, where the whole old one may be.
static void forget_origins(fz_context *ctx, pdf_obj *dict)
{
	static const char *const keys[] = { "Alternates", "OPI", "Metadata", "PieceInfo", "Name", "ID", "Measure", "PtData", "LastModified" };
	int i;

	for (i = 0; i < (int)nelem(keys); i++)
		if (pdf_dict_gets(ctx, dict, keys[i]))
			pdf_dict_dels(ctx, dict, keys[i]);
}

// The areas in pixels of a picture of this size, of which the first row is the top one.
static area *holes_in(fz_context *ctx, const area *areas, int count, int width, int height)
{
	area *holes = fz_malloc_array(ctx, count, area);
	int i;

	for (i = 0; i < count; i++)
		holes[i] = moved_area(&areas[i], fz_make_matrix(width, 0, 0, -height, 0, height));
	return holes;
}

static int is_coarse(const picture *pic, float width, float height)
{
	return width > COARSE_PIXEL * (float)pic->w || height > COARSE_PIXEL * (float)pic->h;
}

// The picture without the holes, as an object of its own, its samples as they are; or NULL if this file cannot read it.
static pdf_obj *strike_samples(fz_context *ctx, pdf_document *doc, pdf_obj *dict, const area *areas, int count, float width, float height)
{
	picture pic = { 0 };
	area *holes = NULL;
	fz_buffer *jpeg = NULL;
	pdf_obj *copy = NULL;

	fz_var(holes);
	fz_var(jpeg);
	fz_var(copy);
	pic.doc = doc;
	pic.dict = dict;
	pic.hole_len = count;
	fz_try(ctx)
	{
		if (describe(ctx, &pic, pdf_to_num(ctx, dict)) && (pic.coding != CODING_JPEG || is_as_described(ctx, &pic, pdf_to_num(ctx, dict))))
		{
			copy = pdf_add_object_drop(ctx, doc, pdf_copy_dict(ctx, dict));
			pic.target = copy;
			pic.holes = holes = holes_in(ctx, areas, count, pic.w, pic.h);
			pic.is_coarse = is_coarse(&pic, width, height);
			forget_origins(ctx, copy);
			if ((pic.coding == CODING_JPEG || pic.coding == CODING_JPX) && pic.tones && (pic.n == 1 || pic.n == 3 || pic.n == 4) &&
				pic.w <= MAX_JPEG_SIDE && pic.h <= MAX_JPEG_SIDE && (int64_t)pic.w * pic.h * pic.n <= MAX_JPEG_SAMPLES)
			{
				jpeg = make_jpeg(ctx, &pic, pic.w, pic.h, STRUCK_QUALITY);
				put_jpeg(ctx, &pic, jpeg, pic.w, pic.h);
			}
			else
			{
				put_shape(ctx, &pic, pic.w, pic.h);
				(void) encode_exact(ctx, &pic, SIZE_MAX, 1);
			}
		}
	}
	fz_always(ctx)
	{
		fz_drop_buffer(ctx, jpeg);
		fz_drop_pixmap(ctx, pic.pixmap);
		fz_free(ctx, holes);
	}
	fz_catch(ctx)
	{
		pdf_drop_obj(ctx, copy);
		fz_rethrow(ctx);
	}
	return copy;
}

// The same from the picture as MuPDF shows it, in plain colors; or NULL if that is no picture but a stencil.
static pdf_obj *strike_shown(fz_context *ctx, pdf_document *doc, pdf_obj *dict, const area *areas, int count, float width, float height)
{
	fz_image *image = pdf_load_image(ctx, doc, dict), *struck = NULL;
	fz_pixmap *shown = NULL, *plain = NULL;
	area *holes = NULL;
	pdf_obj *copy = NULL;

	fz_var(struck);
	fz_var(shown);
	fz_var(plain);
	fz_var(holes);
	fz_var(copy);
	fz_try(ctx)
	{
		if (!image->imagemask)
		{
			picture pic = { 0 };
			row_reader rows = { 0 };
			int y;
			shown = fz_get_pixmap_from_image(ctx, image, NULL, NULL, NULL, NULL);
			plain = fz_convert_pixmap(ctx, shown, fz_device_rgb(ctx), NULL, NULL, fz_default_color_params, 1);
			pic.w = plain->w;
			pic.h = plain->h;
			pic.n = plain->n;
			pic.bpc = 8;
			pic.row_bytes = plain->w * plain->n;
			pic.pixmap = plain;
			pic.hole_len = count;
			pic.holes = holes = holes_in(ctx, areas, count, pic.w, pic.h);
			pic.is_coarse = is_coarse(&pic, width, height);
			open_rows(ctx, &rows, &pic);
			fz_try(ctx)
				for (y = 0; y < pic.h; y++)
				{
					rows.next = y;
					strike_row(&rows, plain->samples + (size_t)y * plain->stride);
				}
			fz_always(ctx)
				close_rows(ctx, &rows);
			fz_catch(ctx)
				fz_rethrow(ctx);
			struck = fz_new_image_from_pixmap(ctx, plain, NULL);
			copy = pdf_add_image(ctx, doc, struck);
		}
	}
	fz_always(ctx)
	{
		fz_drop_image(ctx, image);
		fz_drop_image(ctx, struck);
		fz_drop_pixmap(ctx, shown);
		fz_drop_pixmap(ctx, plain);
		fz_free(ctx, holes);
	}
	fz_catch(ctx)
		fz_rethrow(ctx);
	return copy;
}

// Strikes the picture or the mask alone; NULL if there is no reading it, so nobody can say what of it is marked.
static pdf_obj *strike_alone(fz_context *ctx, pdf_document *doc, pdf_obj *dict, const area *areas, int count, float width, float height)
{
	pdf_obj *copy = NULL;

	fz_var(copy);
	fz_try(ctx)
		copy = strike_samples(ctx, doc, dict, areas, count, width, height);
	fz_catch(ctx)
	{
		fz_rethrow_if(ctx, FZ_ERROR_SYSTEM);
		fz_report_error(ctx);
	}
	if (copy)
		return copy;
	fz_try(ctx)
		copy = strike_shown(ctx, doc, dict, areas, count, width, height);
	fz_catch(ctx)
	{
		fz_rethrow_if(ctx, FZ_ERROR_SYSTEM);
		fz_report_error(ctx);
	}
	return copy;
}

pdf_obj *strike_picture(fz_context *ctx, pdf_document *doc, pdf_obj *dict, const area *areas, int count, float width, float height)
{
	pdf_obj *const keys[] = { PDF_NAME(SMask), PDF_NAME(Mask) };
	pdf_obj *copy = strike_alone(ctx, doc, dict, areas, count, width, height);
	pdf_obj *mask = NULL;
	int i;

	fz_var(mask);
	fz_var(copy);
	fz_try(ctx)
		for (i = 0; copy && i < (int)nelem(keys); i++)
		{
			pdf_obj *old = pdf_dict_get(ctx, dict, keys[i]);
			if (!pdf_is_stream(ctx, old))
				continue;
			mask = strike_alone(ctx, doc, old, areas, count, width, height);
			if (mask)
				pdf_dict_put(ctx, copy, keys[i], mask);
			else
			{
				pdf_drop_obj(ctx, copy);
				copy = NULL;
			}
			pdf_drop_obj(ctx, mask);
			mask = NULL;
		}
	fz_always(ctx)
		pdf_drop_obj(ctx, mask);
	fz_catch(ctx)
	{
		pdf_drop_obj(ctx, copy);
		fz_rethrow(ctx);
	}
	return copy;
}
