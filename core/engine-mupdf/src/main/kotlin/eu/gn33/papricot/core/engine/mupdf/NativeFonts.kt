// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer

/**
 * The app's own native functions for font files (font_files.c in :third_party:mupdf-android,
 * docs/adr/0078-fonts-for-added-text.md). They throw [RuntimeException] as MuPDF's do.
 */
internal object NativeFonts {
    /** The letters are bold, or italic; or the font's maker lets nobody put it into a document. */
    const val BOLD = 1
    const val ITALIC = 2
    const val NOT_TO_BE_EMBEDDED = 4

    /** Writes the font in [from] anew at the end of [into], checked; false if it is none that can be used. */
    external fun clean(from: Buffer, into: Buffer): Boolean

    /** The names of the family and the style of the font in [from], empty where it has none. */
    external fun names(from: Buffer): Array<String>?

    /** The traits above of the font in [from]. */
    external fun traits(from: Buffer): Int
}
