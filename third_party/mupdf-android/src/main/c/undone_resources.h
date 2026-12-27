// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

#ifndef PAPRICOT_UNDONE_RESOURCES_H
#define PAPRICOT_UNDONE_RESOURCES_H

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// Has MuPDF forget the fonts, pictures and color spaces it added to doc, which are added anew when used next.
void forget_added_resources(fz_context *ctx, pdf_document *doc);

#endif
