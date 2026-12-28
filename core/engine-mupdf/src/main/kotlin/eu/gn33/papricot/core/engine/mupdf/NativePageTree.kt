// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument

/**
 * The app's own native function for the page tree (page_tree.c in :third_party:mupdf-android), called under the document
 * lock: through MuPDF's binding, asking about each of a thousand pages took a seventh of a save.
 */
internal object NativePageTree {
    /**
     * Whether [document] lists a page whose object the file does not have, or not as a page. False for a tree only MuPDF finds
     * its way through, as one with a loop: what is written is still checked for its pages.
     */
    external fun hasUnreadablePages(document: PDFDocument): Boolean
}
