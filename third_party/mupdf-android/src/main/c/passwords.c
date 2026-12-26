// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// A password with a character outside Unicode's first 65,536, such as an emoji, opens a document
// (docs/adr/0074-password-protection.md).
//
// JNI hands the binding a string in modified UTF-8, where such a character is two surrogates of three bytes each, and MuPDF
// takes those bytes for the password. In UTF-8, which is what a PDF is protected with, it is one character of four bytes.
//
// The linker sends every call of pdf_authenticate_password here (--wrap in build.gradle.kts), so MuPDF stays unmodified.

#include "mupdf/fitz.h"
#include "mupdf/pdf.h"

// Far longer than any password: MuPDF reads 2,048 bytes at most.
#define MAX_PASSWORD 2048

// The names --wrap gives the function and its replacement.
int __real_pdf_authenticate_password(fz_context *ctx, pdf_document *doc, const char *password);
int __wrap_pdf_authenticate_password(fz_context *ctx, pdf_document *doc, const char *password);

// Whether the three bytes at s are a surrogate, with its second byte from first to first + 15. Stops at the end of s.
static int is_surrogate(const unsigned char *s, unsigned char first)
{
	return s[0] == 0xED && s[1] >= first && s[1] <= first + 0x0F && (s[2] & 0xC0) == 0x80;
}

int __wrap_pdf_authenticate_password(fz_context *ctx, pdf_document *doc, const char *password)
{
	char utf8[MAX_PASSWORD];
	const unsigned char *s = (const unsigned char *)password;
	size_t n = 0;
	int c;

	if (!password)
		return __real_pdf_authenticate_password(ctx, doc, password);

	while (*s && n + FZ_UTFMAX < sizeof utf8)
	{
		if (is_surrogate(s, 0xA0) && is_surrogate(s + 3, 0xB0))
		{
			c = 0x10000 + (((s[1] & 0x0F) << 16) | ((s[2] & 0x3F) << 10) | ((s[4] & 0x0F) << 6) | (s[5] & 0x3F));
			n += fz_runetochar(utf8 + n, c);
			s += 6;
		}
		else
			utf8[n++] = *s++;
	}
	utf8[n] = 0;
	return __real_pdf_authenticate_password(ctx, doc, utf8);
}
