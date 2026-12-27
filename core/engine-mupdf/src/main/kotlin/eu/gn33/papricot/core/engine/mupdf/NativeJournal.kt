// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument

/**
 * The app's own native functions for a document's journal (own_journal.c in :third_party:mupdf-android,
 * docs/adr/0079-text-on-pages.md), called under the document lock and outside any operation. They throw [RuntimeException] as
 * MuPDF's do.
 */
internal object NativeJournal {
    /** Gives [document] an empty journal and returns its own, which only [putBack] may be given. */
    external fun setAside(document: PDFDocument): Long

    /** Drops the journal [document] has now and puts back [journal], its own. */
    external fun putBack(document: PDFDocument, journal: Long)
}
