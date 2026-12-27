// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

#ifndef PAPRICOT_CFF_NUMBERS_H
#define PAPRICOT_CFF_NUMBERS_H

#include "mupdf/fitz.h"

// Whether the letters of the CFF font in data are found by numbers of their own (CIDs), not by their places. No for what is
// no CFF font.
int has_cff_numbers(const unsigned char *data, size_t len);

// The CFF font with numbers for those of its letters in their order, of which the first is always 0; or NULL if it has none.
fz_buffer *with_cff_numbers(fz_context *ctx, const fz_buffer *font, const int *numbers, int len);

#endif
