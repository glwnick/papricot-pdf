// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import java.io.IOException

/**
 * How a session writes its document for a printer (docs/adr/0028-print.md), whose own reader may leave out annotations and
 * form fields, or draw them another way.
 */
interface DocumentPrinting {
    /**
     * Whether anything but links lies over the pages of the document as it is now: annotations of any kind, form fields and
     * signatures. A document without can be printed as it is. Throws [DocumentDamagedException] if a page cannot be read.
     */
    suspend fun hasMoreThanPages(): Boolean

    /**
     * Writes the document as it is now into [target] as a PDF without a password, in which what a reader sees of its form
     * fields and its digital signatures is part of the pages, and so are its annotations, or, unless [annotations], comments and
     * attached files are left out. A button no printer should print, and an empty place to sign, are left out too. Marks for
     * redaction stay as they are. [work] holds the document meanwhile; both are empty private files, which the caller keeps.
     *
     * The session, its unsaved edits and what can be undone stay as they are. Throws [DocumentDamagedException] if a page cannot
     * be read or what was written does not open again, [IOException] if a file cannot be written, and [IllegalStateException] if
     * the document is not a PDF. Cancelling the call does not stop it once it has begun.
     */
    suspend fun writeForPrint(work: WritableDocumentFile, target: WritableDocumentFile, annotations: Boolean)
}
