// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.PageIndex

/** Edits of the whole document as [DocumentEditParcel]s, each way across the binder. */
internal object DocumentEdits {
    fun encode(edit: DocumentEdit): DocumentEditParcel = DocumentEditParcel().apply {
        when (edit) {
            is DocumentEdit.FlattenAllAnnotations -> action = EngineProtocol.EDIT_FLATTEN_ALL
            is DocumentEdit.ResetForm -> action = EngineProtocol.EDIT_RESET_FORM
            is DocumentEdit.FlattenForm -> action = EngineProtocol.EDIT_FLATTEN_FORM
            is DocumentEdit.AddOutlineEntries -> {
                action = EngineProtocol.EDIT_OUTLINE
                heading = edit.heading
                titles = edit.entries.map { it.title }.toTypedArray()
                pages = edit.entries.map { it.page.value }.toIntArray()
            }
            is DocumentEdit.PageEdit -> throw IllegalArgumentException("An edit of a page: $edit")
        }
    }

    /** The edit [parcel] says, in a document of [pageCount] pages; one of the wrong shape throws [IllegalArgumentException]. */
    fun decode(parcel: DocumentEditParcel, pageCount: Int): DocumentEdit = when (parcel.action) {
        EngineProtocol.EDIT_FLATTEN_ALL -> DocumentEdit.FlattenAllAnnotations
        EngineProtocol.EDIT_RESET_FORM -> DocumentEdit.ResetForm
        EngineProtocol.EDIT_FLATTEN_FORM -> DocumentEdit.FlattenForm
        EngineProtocol.EDIT_OUTLINE -> {
            val titles = requireNotNull(parcel.titles) { "Outline entries without titles" }
            val pages = requireNotNull(parcel.pages) { "Outline entries without pages" }
            require(titles.size == pages.size && pages.all { it in 0 until pageCount }) { "Outline entries of the wrong shape" }
            DocumentEdit.AddOutlineEntries(
                requireNotNull(parcel.heading) { "Outline entries without a heading" },
                titles.zip(pages.toList()) { title, page -> DocumentEdit.OutlineEntry(requireNotNull(title), PageIndex(page)) },
            )
        }
        else -> throw IllegalArgumentException("Unknown edit: ${parcel.action}")
    }
}
