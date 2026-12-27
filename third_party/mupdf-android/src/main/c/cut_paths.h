// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Cuts areas out of shapes (docs/adr/0080-redaction.md).

#ifndef PAPRICOT_CUT_PATHS_H
#define PAPRICOT_CUT_PATHS_H

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// An area with four corners and no dent, whose corners go around it counterclockwise.
typedef struct
{
	fz_point corners[4];
	fz_rect box;
} area;

// Makes the area around the corners, in whatever order they are; returns 0 if there is nothing inside.
int make_area(area *made, const fz_point corners[4]);

// The area as matrix moves it, which must not flatten it.
area moved_area(const area *from, fz_matrix matrix);

// Whether the two have more than an edge in common; other may be flat.
int areas_meet(const area *one, const fz_quad *other);

// Whether all of quad is in the area.
int is_all_in(const area *one, const fz_quad *quad);

// A step of a path: the operator that adds it, 'r' for re and '*' for W*, and its numbers.
typedef struct
{
	char op;
	float n[6];
} path_step;

typedef struct
{
	path_step *steps;
	int len, max;
} path_steps;

void add_step(fz_context *ctx, path_steps *path, char op, float a, float b, float c, float d, float e, float f);

// Gives the steps to proc through the functions of filter.
void write_steps(fz_context *ctx, const path_steps *path, const pdf_processor *filter, pdf_processor *proc);

fz_rect bound_steps(const path_steps *path);

enum cut
{
	CUT_FILL,
	// What is cut out of a clip shows nothing any more, so one that is a mere rectangle stays: it says nothing.
	CUT_CLIP,
	// The line itself, not its width.
	CUT_STROKE,
};

// Writes to left what is left of path without the areas; returns 0, and writes nothing, if that is all of it.
int cut_path(fz_context *ctx, const path_steps *path, const area *areas, int count, enum cut how, path_steps *left);

#endif
