// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Reads and changes by which numbers the letters of a CFF font are found (docs/adr/0078-fonts-for-added-text.md).
//
// The fonts of Chinese, Japanese and Korean have a list of numbers (the charset) that says which letter is which. A font
// cut to a few letters can so keep the numbers they had in the whole one, with nothing in it for the thousands between.
// The format is described in Adobe's Technical Note 5176.

#include "cff_numbers.h"

#include <stdint.h>
#include <string.h>

#define TWO_BYTE_OPERATOR 12
#define ROS_OPERATOR 30
#define CHARSET_OPERATOR 15
#define FOUR_BYTE_NUMBER 29

typedef struct
{
	const unsigned char *data;
	size_t len;
} bytes;

typedef struct
{
	int has_numbers;
	// Where the place of the list of numbers is written, if as four bytes; else 0.
	size_t charset_operand;
} top_dict;

static size_t read_number(bytes font, size_t at, int size)
{
	size_t number = 0;

	while (size-- > 0)
		number = number << 8 | font.data[at++];
	return number;
}

// Where the list (an INDEX) at at ends, and where its first entry is; or 0 if it is none.
static size_t end_of_index(bytes font, size_t at, size_t *first, size_t *first_end)
{
	size_t count, entries, end;
	int size;

	if (at + 2 > font.len)
		return 0;
	count = read_number(font, at, 2);
	*first = *first_end = at + 2;
	if (count == 0)
		return at + 2;
	if (at + 3 > font.len)
		return 0;
	size = font.data[at + 2];
	if (size < 1 || size > 4 || at + 3 + (count + 1) * size > font.len)
		return 0;
	// Places count from the byte before the first entry.
	entries = at + 3 + (count + 1) * size - 1;
	end = read_number(font, at + 3 + count * size, size);
	*first = entries + read_number(font, at + 3, size);
	*first_end = entries + read_number(font, at + 3 + size, size);
	if (end > font.len - entries || *first > *first_end || *first_end > entries + end)
		return 0;
	return entries + end;
}

// How long the operand at at is, which starts with none of the operators' bytes; 0 if it does not end before end.
static size_t operand_length(bytes font, size_t at, size_t end)
{
	unsigned char start = font.data[at];
	size_t len = 1;

	if (start == 28)
		len = 3;
	else if (start == FOUR_BYTE_NUMBER)
		len = 5;
	else if (start >= 247 && start <= 254)
		len = 2;
	else if (start == 30)
	{
		// A number in decimal, two signs to a byte, until one that says it ends.
		while (at + len < end && (font.data[at + len] & 0x0F) != 0x0F)
			len++;
		len++;
	}
	return at + len <= end ? len : 0;
}

static int read_top_dict(bytes font, top_dict *top)
{
	size_t at, end, operand = 0;

	memset(top, 0, sizeof *top);
	if (font.len < 4 || font.data[0] != 1)
		return 0;
	at = end_of_index(font, font.data[2], &at, &end);
	if (at == 0 || end_of_index(font, at, &at, &end) == 0)
		return 0;
	while (at < end)
	{
		unsigned char c = font.data[at];
		if (c > 21)
		{
			size_t len = operand_length(font, at, end);
			if (len == 0)
				return 0;
			operand = c == FOUR_BYTE_NUMBER ? at + 1 : 0;
			at += len;
			continue;
		}
		if (c == TWO_BYTE_OPERATOR)
		{
			if (++at >= end)
				return 0;
			top->has_numbers |= font.data[at] == ROS_OPERATOR;
		}
		else if (c == CHARSET_OPERATOR)
			top->charset_operand = operand;
		at++;
	}
	return 1;
}

int has_cff_numbers(const unsigned char *data, size_t len)
{
	bytes font = { data, len };
	top_dict top;

	return read_top_dict(font, &top) && top.has_numbers;
}

fz_buffer *with_cff_numbers(fz_context *ctx, const fz_buffer *whole, const int *numbers, int len)
{
	bytes font = { whole->data, whole->len };
	fz_buffer *changed;
	top_dict top;
	int i;

	if (!read_top_dict(font, &top) || !top.has_numbers || top.charset_operand == 0 || whole->len > INT32_MAX)
		return NULL;
	changed = fz_new_buffer(ctx, whole->len + 1 + 2 * (size_t)len);
	fz_try(ctx)
	{
		fz_append_data(ctx, changed, whole->data, whole->len);
		// The list goes to the end, as format 0: a number for each letter but the first.
		fz_append_byte(ctx, changed, 0);
		for (i = 1; i < len; i++)
			fz_append_int16_be(ctx, changed, numbers[i]);
		for (i = 0; i < 4; i++)
			changed->data[top.charset_operand + i] = (unsigned char)(whole->len >> (24 - 8 * i));
	}
	fz_catch(ctx)
	{
		fz_drop_buffer(ctx, changed);
		fz_rethrow(ctx);
	}
	return changed;
}
