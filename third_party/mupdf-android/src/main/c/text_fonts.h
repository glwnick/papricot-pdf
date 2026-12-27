// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

#ifndef PAPRICOT_TEXT_FONTS_H
#define PAPRICOT_TEXT_FONTS_H

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// The letters some text uses of each font, with what each of them stands for.
typedef struct text_letters text_letters;

text_letters *new_text_letters(fz_context *ctx);
void drop_text_letters(fz_context *ctx, text_letters *letters);

// A device that draws nothing and adds the letters of all text to letters, which must outlive it.
fz_device *new_letter_device(fz_context *ctx, text_letters *letters);

// Adds font to doc with only the letters it is used for, or finds it there if it was added with the same ones. Returns NULL
// for a font that cannot be cut.
pdf_obj *add_cut_font(fz_context *ctx, pdf_document *doc, fz_font *font, text_letters *letters);

// Whether what is being drawn on this thread is text of the app, whose letters are known.
int draws_known_letters(void);

// Appends the character c in UTF-16, as hexadecimal digits.
void append_utf16(fz_context *ctx, fz_buffer *out, int c);

#endif
