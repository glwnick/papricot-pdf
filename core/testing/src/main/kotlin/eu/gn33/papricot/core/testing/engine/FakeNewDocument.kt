// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.WritableDocumentFile

/** What a fake engine makes of whole documents (docs/adr/0070-merging.md), written into [target] with [saved]. */
internal class FakeNewDocument(private val target: WritableDocumentFile, private val saved: FakeSavedDocuments) {
    private var made = FakePages(emptyList(), emptyList(), emptyList())
    private var id = FIRST_NEW_ID
    private var isOpen = true

    init {
        // As the real engine, which writes the start of the file at once.
        target.write(0, START, 0, START.size)
    }

    fun add(pages: FakePages, title: String?) = step {
        made = FakeForeignPages(pages) { id++ }.addedTo(made, title)
        isOpen = true
    }

    fun finish() = step {
        check(made.pages.isNotEmpty()) { "No document was added" }
        saved.write(FakeDocument(made.pages, outline = made.outline), target)
    }

    fun close() = synchronized(this) { isOpen = false }

    private fun step(block: () -> Unit) = synchronized(this) {
        check(isOpen) { "The new document is finished, failed or closed" }
        isOpen = false
        block()
    }

    private companion object {
        const val FIRST_NEW_ID = 1
        val START = "%PDF-1.7\n".encodeToByteArray()
    }
}
