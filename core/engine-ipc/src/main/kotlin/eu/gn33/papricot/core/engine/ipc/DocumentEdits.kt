// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad

/** Edits of the whole document as [DocumentEditParcel]s, each way across the binder. */
internal object DocumentEdits {
    /** The details an edit sets. */
    private const val DETAILS = 4
    private const val QUAD_CORNERS = 4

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
            is DocumentEdit.SetDetails -> {
                action = EngineProtocol.EDIT_DETAILS
                titles = arrayOf(edit.title, edit.author, edit.subject, edit.keywords)
            }
            is DocumentEdit.RemoveHiddenData -> {
                action = EngineProtocol.EDIT_HIDDEN_DATA
                kinds = edit.kinds.map { it.ordinal }.toIntArray()
            }
            is DocumentEdit.ApplyRedactions -> {
                action = EngineProtocol.EDIT_REDACT
                cleansTitles = edit.titles
                kinds = edit.hidden.map { it.ordinal }.toIntArray()
            }
            is DocumentEdit.MarkForRedaction -> {
                action = EngineProtocol.EDIT_MARK
                pages = edit.areas.map { it.page.value }.toIntArray()
                quadCounts = edit.areas.map { it.quads.size }.toIntArray()
                corners = edit.areas.flatMap { it.quads }.flatMap(::cornersOf).toFloatArray()
            }
            is DocumentEdit.PagesEdit -> encodePages(edit, this)
            is DocumentEdit.PageEdit -> throw IllegalArgumentException("An edit of a page: $edit")
        }
    }

    private fun encodePages(edit: DocumentEdit.PagesEdit, parcel: DocumentEditParcel) {
        parcel.pages = edit.pages.map { it.value }.toIntArray()
        parcel.action = when (edit) {
            is DocumentEdit.MovePages -> EngineProtocol.EDIT_MOVE_PAGES.also { parcel.before = edit.before }
            is DocumentEdit.RotatePages -> EngineProtocol.EDIT_ROTATE_PAGES.also { parcel.quarterTurns = edit.quarterTurns }
            is DocumentEdit.DeletePages -> EngineProtocol.EDIT_DELETE_PAGES
            is DocumentEdit.DuplicatePages -> EngineProtocol.EDIT_DUPLICATE_PAGES
            is DocumentEdit.InsertBlankPage -> EngineProtocol.EDIT_BLANK_PAGE.also {
                parcel.before = edit.before
                parcel.width = edit.size.width
                parcel.height = edit.size.height
            }
            is DocumentEdit.InsertPages -> throw IllegalArgumentException("An edit with a file of its own: $edit")
        }
    }

    /** An edit of the pages themselves; the engine checks it against the pages the document has once the edit's turn comes. */
    private fun decodePages(parcel: DocumentEditParcel): DocumentEdit.PagesEdit {
        val pages = parcel.pages.orEmpty().map(::PageIndex)
        return when (parcel.action) {
            EngineProtocol.EDIT_MOVE_PAGES -> DocumentEdit.MovePages(pages, parcel.before)
            EngineProtocol.EDIT_ROTATE_PAGES -> DocumentEdit.RotatePages(pages, parcel.quarterTurns)
            EngineProtocol.EDIT_DELETE_PAGES -> DocumentEdit.DeletePages(pages)
            EngineProtocol.EDIT_DUPLICATE_PAGES -> DocumentEdit.DuplicatePages(pages)
            EngineProtocol.EDIT_BLANK_PAGE -> DocumentEdit.InsertBlankPage(parcel.before, PageSize(parcel.width, parcel.height))
            else -> throw IllegalArgumentException("Unknown edit: ${parcel.action}")
        }
    }

    private fun hiddenDataOf(parcel: DocumentEditParcel): Set<HiddenData> =
        parcel.kinds.orEmpty().mapTo(HashSet()) { requireNotNull(HiddenData.entries.getOrNull(it)) { "Unknown hidden data: $it" } }

    private fun cornersOf(quad: Quad): List<Float> =
        listOf(quad.upperLeft, quad.upperRight, quad.lowerLeft, quad.lowerRight).flatMap { listOf(it.x, it.y) }

    private fun areasOf(parcel: DocumentEditParcel): List<DocumentEdit.RedactionArea> {
        val pages = parcel.pages.orEmpty()
        val counts = parcel.quadCounts.orEmpty()
        val corners = (parcel.corners ?: FloatArray(0)).asList().chunked(2)
        require(counts.size == pages.size && counts.all { it >= 0 } && corners.all { it.size == 2 }) { "Marks of the wrong shape" }
        require(corners.size.toLong() == counts.sumOf { it.toLong() } * QUAD_CORNERS) { "Marks with the wrong number of corners" }
        val quads = corners.map { (x, y) -> Point(x, y) }.chunked(QUAD_CORNERS) { Quad(it[0], it[1], it[2], it[QUAD_CORNERS - 1]) }
        var next = 0
        return pages.zip(counts) { page, count ->
            DocumentEdit.RedactionArea(PageIndex(page), quads.subList(next, next + count)).also { next += count }
        }
    }

    private fun IntArray?.orEmpty() = this ?: IntArray(0)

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
        EngineProtocol.EDIT_DETAILS -> {
            val texts = parcel.titles.orEmpty()
            require(texts.size == DETAILS) { "Details of the wrong shape" }
            val (title, author, subject) = texts
            DocumentEdit.SetDetails(title, author, subject, keywords = texts.last())
        }
        EngineProtocol.EDIT_HIDDEN_DATA -> DocumentEdit.RemoveHiddenData(hiddenDataOf(parcel))
        EngineProtocol.EDIT_MARK -> DocumentEdit.MarkForRedaction(areasOf(parcel))
        EngineProtocol.EDIT_REDACT -> DocumentEdit.ApplyRedactions(parcel.cleansTitles, hiddenDataOf(parcel))
        else -> decodePages(parcel)
    }
}
