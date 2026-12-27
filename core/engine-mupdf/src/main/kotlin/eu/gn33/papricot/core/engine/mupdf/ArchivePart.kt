// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument

/**
 * Which part of PDF/A, the standard for archives, this document says in its XMP that it follows (docs/adr/0081-pdf-a-after-changes.md);
 * null if it says none, or cannot be read.
 */
internal fun PDFDocument.archivePart(): Int? = DocumentDetails.packetOf(this)
    ?.let { ARCHIVE.find(String(it, Charsets.ISO_8859_1)) }?.groupValues?.last()?.toIntOrNull()

/** The part's number, as an element or an attribute. */
private val ARCHIVE = Regex("""pdfaid:part\s*(?:=\s*["']|>)\s*(\d)\s*["'<]""")
