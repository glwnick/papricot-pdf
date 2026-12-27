// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Cuts areas out of shapes, so that a file no longer says what was under a mark (docs/adr/0080-redaction.md).
//
// An outline that is filled is cut along each edge of the area in turn: what lies outside the edge is kept, what lies inside
// goes on to the next, and what is left inside all four is dropped. Cutting an outline along a line and closing it there keeps how
// often it goes around each point, so either rule of filling works on the pieces as on the whole, and pieces next to each
// other share an edge that cancels out within one path. Curves stay curves.

#include "cut_paths.h"

#include <math.h>
#include <string.h>

#define EDGES 4
// A curve crosses a line three times at most.
#define MAX_CROSSINGS 3
// How often a curve is halved to find where it crosses one.
#define MAX_HALVINGS 30
// What is thinner than this share of the area is only where the two touch.
#define THIN 1e-3

typedef struct
{
	double x, y;
} point;

// A line from a to d, or a curve.
typedef struct segment segment;
struct segment
{
	segment *next;
	int is_curve;
	point a, b, c, d;
};

typedef struct outline outline;
struct outline
{
	outline *next;
	segment *first, *last;
	int closed;
};

int make_area(area *made, const fz_point corners[4])
{
	fz_point middle = { 0, 0 };
	float angles[EDGES], size = 0;
	int i, j;

	for (i = 0; i < EDGES; i++)
	{
		if (!isfinite(corners[i].x) || !isfinite(corners[i].y))
			return 0;
		middle.x += corners[i].x / EDGES;
		middle.y += corners[i].y / EDGES;
	}
	for (i = 0; i < EDGES; i++)
	{
		float angle = atan2f(corners[i].y - middle.y, corners[i].x - middle.x);
		for (j = i; j > 0 && angles[j - 1] > angle; j--)
		{
			angles[j] = angles[j - 1];
			made->corners[j] = made->corners[j - 1];
		}
		angles[j] = angle;
		made->corners[j] = corners[i];
	}
	made->box = fz_empty_rect;
	made->box.x0 = made->box.x1 = corners[0].x;
	made->box.y0 = made->box.y1 = corners[0].y;
	for (i = 0; i < EDGES; i++)
	{
		fz_point p = made->corners[i], q = made->corners[(i + 1) % EDGES];
		size += p.x * q.y - q.x * p.y;
		made->box = fz_include_point_in_rect(made->box, p);
	}
	return size > 0;
}

area moved_area(const area *from, fz_matrix matrix)
{
	fz_point corners[EDGES];
	area made = *from;
	int i;

	for (i = 0; i < EDGES; i++)
		corners[i] = fz_transform_point(from->corners[i], matrix);
	(void) make_area(&made, corners);
	return made;
}

static void span(const fz_point *points, double nx, double ny, double *low, double *high)
{
	int i;

	*low = INFINITY;
	*high = -INFINITY;
	for (i = 0; i < EDGES; i++)
	{
		double at = points[i].x * nx + points[i].y * ny;
		*low = fmin(*low, at);
		*high = fmax(*high, at);
	}
}

// Whether a line along one of the edges of points lies between the two.
static int is_parted(const fz_point *points, const fz_point *one, const fz_point *other)
{
	int i;

	for (i = 0; i < EDGES; i++)
	{
		fz_point p = points[i], q = points[(i + 1) % EDGES];
		double nx = q.y - p.y, ny = p.x - q.x, length = hypot(nx, ny);
		double low, high, other_low, other_high, slack;
		if (length == 0)
			continue;
		span(one, nx / length, ny / length, &low, &high);
		span(other, nx / length, ny / length, &other_low, &other_high);
		slack = (high - low) * THIN;
		if (other_high <= low + slack || other_low >= high - slack)
			return 1;
	}
	return 0;
}

int areas_meet(const area *one, const fz_quad *other)
{
	fz_point points[EDGES] = { other->ll, other->lr, other->ur, other->ul };

	return !is_parted(one->corners, one->corners, points) && !is_parted(points, one->corners, points);
}

int is_all_in(const area *one, const fz_quad *quad)
{
	fz_point points[EDGES] = { quad->ll, quad->lr, quad->ur, quad->ul };
	int i, j;

	for (i = 0; i < EDGES; i++)
	{
		fz_point p = one->corners[i], q = one->corners[(i + 1) % EDGES];
		double length = hypot(q.x - p.x, q.y - p.y);
		for (j = 0; j < EDGES; j++)
		{
			double in = ((double)q.x - p.x) * ((double)points[j].y - p.y) - ((double)q.y - p.y) * ((double)points[j].x - p.x);
			if (in < -1e-4 * length)
				return 0;
		}
	}
	return 1;
}

void add_step(fz_context *ctx, path_steps *path, char op, float a, float b, float c, float d, float e, float f)
{
	if (path->len == path->max)
	{
		int max = path->max ? path->max * 2 : 32;
		path->steps = fz_realloc_array(ctx, path->steps, max, path_step);
		path->max = max;
	}
	path->steps[path->len++] = (path_step) { op, { a, b, c, d, e, f } };
}

void write_steps(fz_context *ctx, const path_steps *path, const pdf_processor *filter, pdf_processor *proc)
{
	int i;

	for (i = 0; i < path->len; i++)
	{
		const float *n = path->steps[i].n;
		switch (path->steps[i].op)
		{
		case 'm': filter->op_m(ctx, proc, n[0], n[1]); break;
		case 'l': filter->op_l(ctx, proc, n[0], n[1]); break;
		case 'c': filter->op_c(ctx, proc, n[0], n[1], n[2], n[3], n[4], n[5]); break;
		case 'v': filter->op_v(ctx, proc, n[0], n[1], n[2], n[3]); break;
		case 'y': filter->op_y(ctx, proc, n[0], n[1], n[2], n[3]); break;
		case 'h': filter->op_h(ctx, proc); break;
		case 'r': filter->op_re(ctx, proc, n[0], n[1], n[2], n[3]); break;
		case 'W': filter->op_W(ctx, proc); break;
		case '*': filter->op_Wstar(ctx, proc); break;
		}
	}
}

static fz_rect include(fz_rect box, int *any, float x, float y)
{
	fz_point p = { x, y };
	fz_rect only = { x, y, x, y };

	if (*any)
		return fz_include_point_in_rect(box, p);
	*any = 1;
	return only;
}

fz_rect bound_steps(const path_steps *path)
{
	fz_rect box = fz_empty_rect;
	int i, j, any = 0;

	for (i = 0; i < path->len; i++)
	{
		const path_step *step = &path->steps[i];
		int points = step->op == 'c' ? 3 : step->op == 'v' || step->op == 'y' ? 2 : step->op == 'm' || step->op == 'l' ? 1 : 0;
		for (j = 0; j < points; j++)
			box = include(box, &any, step->n[2 * j], step->n[2 * j + 1]);
		if (step->op == 'r')
		{
			box = include(box, &any, step->n[0], step->n[1]);
			box = include(box, &any, step->n[0] + step->n[2], step->n[1] + step->n[3]);
		}
	}
	return box;
}

static int same(point p, point q)
{
	return p.x == q.x && p.y == q.y;
}

static point between(point p, point q, double t)
{
	point made = { p.x + (q.x - p.x) * t, p.y + (q.y - p.y) * t };

	return made;
}

// Adds a segment to the end of what, with a line to its beginning if there is a gap.
static void append(fz_context *ctx, fz_pool *pool, outline *what, const segment *from)
{
	segment *made;

	if (what->last && !same(what->last->d, from->a))
	{
		segment line = { NULL, 0, what->last->d, what->last->d, from->a, from->a };
		append(ctx, pool, what, &line);
	}
	made = fz_pool_alloc(ctx, pool, sizeof *made);
	*made = *from;
	made->next = NULL;
	if (what->last)
		what->last->next = made;
	else
		what->first = made;
	what->last = made;
}

static void append_line(fz_context *ctx, fz_pool *pool, outline *what, point a, point d)
{
	segment line = { NULL, 0, a, a, d, d };

	append(ctx, pool, what, &line);
}

static outline *new_outline(fz_context *ctx, fz_pool *pool, int closed)
{
	outline *made = fz_pool_alloc(ctx, pool, sizeof *made);

	memset(made, 0, sizeof *made);
	made->closed = closed;
	return made;
}

// Splits a segment at t into two.
static void split(const segment *from, double t, segment *before, segment *after)
{
	*before = *after = *from;
	if (!from->is_curve)
	{
		before->d = before->c = after->a = after->b = between(from->a, from->d, t);
		return;
	}
	{
		point ab = between(from->a, from->b, t), bc = between(from->b, from->c, t), cd = between(from->c, from->d, t);
		point abc = between(ab, bc, t), bcd = between(bc, cd, t);
		before->b = ab;
		before->c = abc;
		after->b = bcd;
		after->c = cd;
		before->d = after->a = between(abc, bcd, t);
	}
}

// Finds where the curve with these distances from a line crosses it, between from and to.
static void find_crossings(const double at[4], double from, double to, int depth, double *found, int *count)
{
	double left[4], right[4], middle = (from + to) / 2;
	int i, above = 0, below = 0;

	for (i = 0; i < 4; i++)
	{
		above |= at[i] > 0;
		below |= at[i] < 0;
	}
	if (!above || !below || *count == MAX_CROSSINGS)
		return;
	if (depth == MAX_HALVINGS)
	{
		// Ends that lie on the same side only come close to the line.
		if ((at[0] < 0) != (at[3] < 0))
			found[(*count)++] = middle;
		return;
	}
	left[0] = at[0];
	left[1] = (at[0] + at[1]) / 2;
	left[2] = (at[0] + 2 * at[1] + at[2]) / 4;
	left[3] = right[0] = (at[0] + 3 * at[1] + 3 * at[2] + at[3]) / 8;
	right[1] = (at[1] + 2 * at[2] + at[3]) / 4;
	right[2] = (at[2] + at[3]) / 2;
	right[3] = at[3];
	find_crossings(left, from, middle, depth + 1, found, count);
	find_crossings(right, middle, to, depth + 1, found, count);
}

// How far p is to the left of the edge from the corner number edge, that is how far inside.
static double inside(const area *hole, int edge, point p)
{
	fz_point from = hole->corners[edge], to = hole->corners[(edge + 1) % EDGES];
	double length = hypot(to.x - from.x, to.y - from.y);

	if (length == 0)
		return 0;
	return (((double)to.x - from.x) * (p.y - from.y) - ((double)to.y - from.y) * (p.x - from.x)) / length;
}

// Where the segment crosses the line along an edge, in order.
static int crossings(const segment *s, const area *hole, int edge, double *found)
{
	double at[4] = { inside(hole, edge, s->a), inside(hole, edge, s->b), inside(hole, edge, s->c), inside(hole, edge, s->d) };
	int count = 0;

	if (s->is_curve)
		find_crossings(at, 0, 1, 0, found, &count);
	else if ((at[0] < 0 && at[3] > 0) || (at[0] > 0 && at[3] < 0))
		found[count++] = at[0] / (at[0] - at[3]);
	return count;
}

static point middle_of(const segment *s)
{
	segment before, after;

	split(s, 0.5, &before, &after);
	return before.d;
}

static fz_rect bound_outline(const outline *what)
{
	fz_rect box = fz_empty_rect;
	const segment *s;
	int any = 0;

	for (s = what->first; s; s = s->next)
	{
		box = include(box, &any, s->a.x, s->a.y);
		box = include(box, &any, s->d.x, s->d.y);
		if (s->is_curve)
		{
			box = include(box, &any, s->b.x, s->b.y);
			box = include(box, &any, s->c.x, s->c.y);
		}
	}
	return box;
}

// Whether what is nothing but a line, or a sliver as wide as the error of cutting.
static int is_thin(const outline *what, const area *hole)
{
	fz_rect box = bound_outline(what);
	float size = fz_max(hole->box.x1 - hole->box.x0, hole->box.y1 - hole->box.y0) * THIN;

	return box.x1 - box.x0 <= size || box.y1 - box.y0 <= size;
}

// The part of a closed outline on one side of the line along an edge, or NULL.
static outline *part_beside(fz_context *ctx, fz_pool *pool, const outline *what, const area *hole, int edge, int in)
{
	outline *part = new_outline(ctx, pool, 1);
	const segment *s;

	for (s = what->first; s; s = s->next)
	{
		double at[MAX_CROSSINGS];
		int i, count = crossings(s, hole, edge, at);
		segment rest = *s;
		double done = 0;
		for (i = 0; i <= count; i++)
		{
			segment piece = rest;
			double side;
			if (i < count)
			{
				split(&rest, (at[i] - done) / (1 - done), &piece, &rest);
				done = at[i];
			}
			side = inside(hole, edge, middle_of(&piece));
			if (in ? side >= 0 : side <= 0)
				append(ctx, pool, part, &piece);
		}
	}
	if (!part->first)
		return NULL;
	if (!same(part->last->d, part->first->a))
		append_line(ctx, pool, part, part->last->d, part->first->a);
	return part;
}

// Whether what is a rectangle with upright sides around all of the hole.
static int is_rectangle(const outline *what)
{
	const segment *s;
	int count = 0;

	for (s = what->first; s; s = s->next)
	{
		if (same(s->a, s->d))
			continue;
		if (s->is_curve || (s->a.x != s->d.x && s->a.y != s->d.y))
			return 0;
		count++;
	}
	return count == EDGES;
}

static int is_around(const outline *what, const area *hole)
{
	fz_rect box;

	if (!is_rectangle(what))
		return 0;
	box = bound_outline(what);
	return box.x0 <= hole->box.x0 && box.y0 <= hole->box.y0 && box.x1 >= hole->box.x1 && box.y1 >= hole->box.y1;
}

static int is_apart(const outline *what, const area *hole)
{
	fz_rect box = bound_outline(what);

	return box.x0 >= hole->box.x1 || box.x1 <= hole->box.x0 || box.y0 >= hole->box.y1 || box.y1 <= hole->box.y0;
}

// Adds what is left of a filled outline without the hole to the list left; returns whether anything went.
static int cut_filled(fz_context *ctx, fz_pool *pool, outline *what, const area *hole, outline **left)
{
	outline *rest = what, *parts = NULL, *part;
	int edge;

	// A page's background is cut out of nowhere: what it looks like under the mark is what it looks like beside it.
	if (!is_apart(what, hole) && !is_around(what, hole))
	{
		for (edge = 0; edge < EDGES && rest; edge++)
		{
			if (hole->corners[edge].x == hole->corners[(edge + 1) % EDGES].x && hole->corners[edge].y == hole->corners[(edge + 1) % EDGES].y)
				continue;
			part = part_beside(ctx, pool, rest, hole, edge, 0);
			if (part && !is_thin(part, hole))
			{
				part->next = parts;
				parts = part;
			}
			rest = part_beside(ctx, pool, rest, hole, edge, 1);
		}
		if (rest && !is_thin(rest, hole))
		{
			while (parts)
			{
				part = parts;
				parts = part->next;
				part->next = *left;
				*left = part;
			}
			return 1;
		}
	}
	what->next = *left;
	*left = what;
	return 0;
}

static int compare(const void *one, const void *other)
{
	double difference = *(const double *)one - *(const double *)other;

	return difference < 0 ? -1 : difference > 0;
}

// Whether the piece runs inside the hole, not only along its edge.
static int is_covered(const segment *piece, const area *hole)
{
	point middle = middle_of(piece);
	double slack = fz_max(hole->box.x1 - hole->box.x0, hole->box.y1 - hole->box.y0) * 1e-6;
	int edge;

	for (edge = 0; edge < EDGES; edge++)
		if (!same((point) { hole->corners[edge].x, hole->corners[edge].y },
				(point) { hole->corners[(edge + 1) % EDGES].x, hole->corners[(edge + 1) % EDGES].y }) &&
			inside(hole, edge, middle) <= slack)
			return 0;
	return 1;
}

// Adds what is left of a line without the hole to the list left; returns whether anything went.
static int cut_line(fz_context *ctx, fz_pool *pool, outline *what, const area *hole, outline **left)
{
	outline *pieces = NULL, *open = NULL, *first = NULL;
	const segment *s;
	int any = 0, begins = 0;

	if (!is_apart(what, hole))
	{
		for (s = what->first; s; s = s->next)
		{
			double at[EDGES * MAX_CROSSINGS];
			int i, edge, count = 0;
			segment rest = *s;
			double done = 0;
			for (edge = 0; edge < EDGES; edge++)
				count += crossings(s, hole, edge, at + count);
			qsort(at, count, sizeof *at, compare);
			for (i = 0; i <= count; i++)
			{
				segment piece = rest;
				if (i < count)
				{
					if (at[i] <= done || at[i] >= 1)
						continue;
					split(&rest, (at[i] - done) / (1 - done), &piece, &rest);
					done = at[i];
				}
				if (is_covered(&piece, hole))
				{
					any = 1;
					open = NULL;
					continue;
				}
				if (!open)
				{
					open = new_outline(ctx, pool, 0);
					open->next = pieces;
					pieces = open;
					if (!first)
					{
						first = open;
						begins = !any;
					}
				}
				append(ctx, pool, open, &piece);
			}
		}
	}
	if (!any)
	{
		what->next = *left;
		*left = what;
		return 0;
	}
	// One that went around goes on past its beginning, with the corner it had there.
	if (what->closed && begins && open && open != first)
	{
		for (s = first->first; s; s = s->next)
			append(ctx, pool, open, s);
		first->first = NULL;
	}
	while (pieces)
	{
		outline *piece = pieces;
		pieces = piece->next;
		if (!piece->first)
			continue;
		piece->next = *left;
		*left = piece;
	}
	return 1;
}

// Reads the steps into outlines, in order. Those that are filled are closed, as filling does.
static outline *read_outlines(fz_context *ctx, fz_pool *pool, const path_steps *path, int filled)
{
	outline *all = NULL, **end = &all, *open = NULL;
	point at = { 0, 0 }, start = { 0, 0 };
	int i;

	for (i = 0; i < path->len; i++)
	{
		const float *n = path->steps[i].n;
		char op = path->steps[i].op;
		segment made = { NULL, 0, at, at, at, at };
		if (op == 'm')
		{
			at.x = n[0];
			at.y = n[1];
			start = at;
			open = NULL;
			continue;
		}
		if (op != 'h' && op != 'l' && op != 'c' && op != 'v' && op != 'y' && op != 'r')
			continue;
		if (op == 'r')
		{
			start.x = n[0];
			start.y = n[1];
			at = start;
			open = NULL;
		}
		if (!open)
		{
			open = new_outline(ctx, pool, 0);
			*end = open;
			end = &open->next;
		}
		switch (op)
		{
		case 'l':
			made.c = made.d = (point) { n[0], n[1] };
			break;
		case 'c':
			made.is_curve = 1;
			made.b = (point) { n[0], n[1] };
			made.c = (point) { n[2], n[3] };
			made.d = (point) { n[4], n[5] };
			break;
		case 'v':
			made.is_curve = 1;
			made.c = (point) { n[0], n[1] };
			made.d = (point) { n[2], n[3] };
			break;
		case 'y':
			made.is_curve = 1;
			made.b = (point) { n[0], n[1] };
			made.c = made.d = (point) { n[2], n[3] };
			break;
		case 'r':
			{
				point right = { (double)n[0] + n[2], n[1] }, across = { (double)n[0] + n[2], (double)n[1] + n[3] }, up = { n[0], (double)n[1] + n[3] };
				append_line(ctx, pool, open, start, right);
				append_line(ctx, pool, open, right, across);
				append_line(ctx, pool, open, across, up);
				made.a = made.b = up;
			}
			/* fallthrough */
		case 'h':
			made.c = made.d = start;
			break;
		}
		if ((op != 'h' && op != 'r') || !same(made.a, made.d) || !open->first)
			append(ctx, pool, open, &made);
		at = made.d;
		if (op == 'h' || op == 'r')
		{
			open->closed = 1;
			open = NULL;
		}
	}
	if (filled)
		for (open = all; open; open = open->next)
		{
			if (!same(open->last->d, open->first->a))
				append_line(ctx, pool, open, open->last->d, open->first->a);
			open->closed = 1;
		}
	return all;
}

static void write_outlines(fz_context *ctx, const outline *what, path_steps *to)
{
	const segment *s;

	for (; what; what = what->next)
	{
		add_step(ctx, to, 'm', what->first->a.x, what->first->a.y, 0, 0, 0, 0);
		for (s = what->first; s; s = s->next)
		{
			if (s->is_curve)
				add_step(ctx, to, 'c', s->b.x, s->b.y, s->c.x, s->c.y, s->d.x, s->d.y);
			// The way back to the beginning is what closing means.
			else if (s->next || !what->closed || s == what->first || !same(s->d, what->first->a))
				add_step(ctx, to, 'l', s->d.x, s->d.y, 0, 0, 0, 0);
		}
		if (what->closed)
			add_step(ctx, to, 'h', 0, 0, 0, 0, 0, 0);
	}
}

static outline *reversed(outline *all)
{
	outline *back = NULL;

	while (all)
	{
		outline *next = all->next;
		all->next = back;
		back = all;
		all = next;
	}
	return back;
}

int cut_path(fz_context *ctx, const path_steps *path, const area *areas, int count, enum cut how, path_steps *left)
{
	fz_pool *pool = fz_new_pool(ctx);
	int i, any = 0;

	fz_var(any);
	fz_try(ctx)
	{
		outline *all = read_outlines(ctx, pool, path, how != CUT_STROKE);
		if (how != CUT_CLIP || !all || all->next || !is_rectangle(all))
		{
			for (i = 0; i < count; i++)
			{
				outline *next = NULL;
				while (all)
				{
					outline *what = all;
					all = what->next;
					any |= how == CUT_STROKE ? cut_line(ctx, pool, what, &areas[i], &next) : cut_filled(ctx, pool, what, &areas[i], &next);
				}
				all = reversed(next);
			}
			if (any)
				write_outlines(ctx, all, left);
		}
	}
	fz_always(ctx)
		fz_drop_pool(ctx, pool);
	fz_catch(ctx)
		fz_rethrow(ctx);
	return any;
}
