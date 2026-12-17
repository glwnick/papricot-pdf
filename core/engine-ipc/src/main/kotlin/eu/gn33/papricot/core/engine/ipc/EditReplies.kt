// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex

/** Edit outcomes as they cross binder (EditReply); one of the wrong shape throws [IllegalArgumentException]. */
internal object EditReplies {
    private const val NO_ID = 0
    private const val FLOATS_PER_BOX = 4
    private const val LEFT = 0
    private const val TOP = 1
    private const val RIGHT = 2
    private const val BOTTOM = 3

    fun encode(result: EditResult, reply: EditReply) {
        reply.changedPages = result.changes.map { it.page.value }.toIntArray()
        reply.areaCounts = result.changes.map { it.areas.size }.toIntArray()
        reply.areas = result.changes.flatMap { it.areas }.flatMap { listOf(it.left, it.top, it.right, it.bottom) }.toFloatArray()
        reply.added = result.added?.value ?: NO_ID
        reply.outlineChanged = result.outlineChanged
        encode(result.state, reply)
    }

    fun encode(state: EditState, reply: EditReply) {
        reply.canUndo = state.canUndo
        reply.canRedo = state.canRedo
        reply.hasUnsavedChanges = state.hasUnsavedChanges
        reply.savesInFull = state.savesInFull
    }

    /** The outcome [reply] carries; changes to pages outside [pageCount] throw. */
    fun decodeResult(reply: EditReply, pageCount: Int): EditResult {
        val pages = reply.changedPages ?: IntArray(0)
        val counts = reply.areaCounts ?: IntArray(0)
        val areas = reply.areas ?: FloatArray(0)
        require(counts.size == pages.size && counts.all { it >= 0 }) { "Changes of the wrong shape" }
        require(counts.sumOf { it.toLong() } * FLOATS_PER_BOX == areas.size.toLong()) { "Changes of the wrong shape" }
        var at = 0
        val changes = pages.indices.map { index ->
            require(pages[index] in 0 until pageCount) { "A change outside the document: ${pages[index]}" }
            val boxes = List(counts[index]) {
                val box = AnnotationParcels.boxOf(areas[at + LEFT], areas[at + TOP], areas[at + RIGHT], areas[at + BOTTOM])
                at += FLOATS_PER_BOX
                box
            }
            PageChange(PageIndex(pages[index]), boxes)
        }
        return EditResult(changes, decodeState(reply), reply.added.takeIf { it != NO_ID }?.let(::AnnotationId), reply.outlineChanged)
    }

    fun decodeState(reply: EditReply) = EditState(reply.canUndo, reply.canRedo, reply.hasUnsavedChanges, reply.savesInFull)
}
