// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/**
 * A PDF an engine makes of whole documents, one after the other (docs/adr/0070-merging.md), as
 * [DocumentSaving.extractPages] makes one of pages. It is written as documents are added, so none of them needs to stay
 * open and only a little of what it has is ever in memory. After a call that failed or was cancelled, it can only be closed.
 */
interface NewDocument : AutoCloseable {
    /**
     * Adds all pages of [source] with their unsaved edits, their annotations, form fields and layers, the links between them,
     * and its outline: below an entry [title] that leads to the first of them, or without one at the top. A form field called
     * as one of a document before it gets a name of its own. [source] is another document of the same engine, and stays as it is.
     *
     * Throws [DocumentDamagedException] if [source] cannot give its pages, [java.io.IOException] if the file cannot be
     * written, [EngineDiedException], and [IllegalStateException] if [source] is not a PDF or this is finished, failed or closed.
     */
    suspend fun add(source: DocumentSession, title: String? = null)

    /** Ends the file and checks that it opens again with all its pages. Throws as [add] does, and if nothing was added. */
    suspend fun finish()

    /** Gives up what it holds; the file stays the caller's. Without [finish], what is in it is not a PDF. */
    override fun close()
}
