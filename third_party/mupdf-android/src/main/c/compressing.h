// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// What makes a document smaller (docs/adr/0076-compressing.md); compressing.c calls it for the app.

#ifndef PAPRICOT_COMPRESSING_H
#define PAPRICOT_COMPRESSING_H

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// How large a picture is shown when nobody can tell.
#define ANY_SIZE INFINITY

// What the content of a document uses: the letters of each font, and how large each picture is shown.
typedef struct content_walk content_walk;

content_walk *new_content_walk(fz_context *ctx, pdf_document *doc);
void drop_content_walk(fz_context *ctx, content_walk *walk);

// Goes through what page shows, with the looks of its annotations. An error leaves the walk usable but unsure.
void walk_page(fz_context *ctx, content_walk *walk, int page);

// Goes through the form, tiling pattern or Type 3 font with this number, unless a page came to it already.
void walk_object(fz_context *ctx, content_walk *walk, int num);

// Leaves only the letters used in every font that was in the document whole, and returns how many fonts got smaller.
int cut_fonts(fz_context *ctx, content_walk *walk);

// A digest of the outline of glyph gid, by which one in a font and in what was cut from it are told to be the same.
void sum_outline(fz_context *ctx, fz_font *font, int gid, unsigned char digest[16]);

typedef void picture_size_fn(fz_context *ctx, void *arg, int num, float width, float height);

// Calls fn with the size in points at which each picture is shown at its largest.
void picture_sizes(fz_context *ctx, content_walk *walk, picture_size_fn *fn, void *arg);
int count_pictures(fz_context *ctx, content_walk *walk);

// Whether anything the walk came to draws the picture, form, pattern or gradient with this number.
int is_drawn(fz_context *ctx, content_walk *walk, int num);

// The letters shown of the Type 3 font with this number, a bit for each of 256; NULL if there are none.
const unsigned char *drawn_letters(fz_context *ctx, content_walk *walk, int num);

// Encodes the picture with this number anew: the very same if quality is 0, else as a JPEG with at most width times height
// pixels where that is worth it. Returns its new length, or 0 if it would not get smaller; it is replaced only if replace.
size_t encode_picture(fz_context *ctx, pdf_document *doc, int num, int width, int height, int quality, int replace);

// Whether MuPDF takes every layer for shown on this thread (hidden_layers.c).
void show_all_layers(int shown);

#endif
