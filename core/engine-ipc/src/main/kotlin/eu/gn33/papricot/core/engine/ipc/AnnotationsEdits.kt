// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect

/** Edits of annotations already on a page as [AnnotationsEditParcel]s, each way across the binder. */
internal object AnnotationsEdits {
    private const val NONE = -1
    private const val RECT_FLOATS = 4
    private const val PLACEMENT_FLOATS = 8
    private const val FLOATS_PER_POINT = 2

    /** [edit] as a parcel; null for edits that are not of annotations already on the page. */
    fun encode(edit: DocumentEdit.PageEdit): AnnotationsEditParcel? = when (edit) {
        is DocumentEdit.DeleteAnnotations -> parcel(EngineProtocol.EDIT_DELETE) { ids = idsOf(edit.ids) }
        is DocumentEdit.MoveAnnotations -> parcel(EngineProtocol.EDIT_MOVE) {
            ids = idsOf(edit.ids)
            placement = with(edit.placement) {
                floatArrayOf(from.left, from.top, from.right, from.bottom, to.left, to.top, to.right, to.bottom)
            }
        }
        is DocumentEdit.RestyleAnnotations -> parcel(EngineProtocol.EDIT_RESTYLE) {
            ids = idsOf(edit.ids)
            color = edit.color ?: NONE
            opacity = edit.opacity ?: NONE.toFloat()
        }
        is DocumentEdit.EraseInk -> parcel(EngineProtocol.EDIT_ERASE) {
            path = edit.path.flatMap { listOf(it.x, it.y) }.toFloatArray()
            radius = edit.radius
        }
        is DocumentEdit.FlattenAnnotations -> parcel(EngineProtocol.EDIT_FLATTEN) { ids = idsOf(edit.ids) }
        is DocumentEdit.AddAnnotation, is DocumentEdit.ChangeAnnotation, is DocumentEdit.AddStamp,
        is DocumentEdit.FieldEdit,
        -> null
    }

    /** The edit [parcel] says, on [page]; one of the wrong shape throws [IllegalArgumentException]. */
    fun decode(page: PageIndex, parcel: AnnotationsEditParcel): DocumentEdit {
        val ids = parcel.ids?.map(::AnnotationId).orEmpty()
        return when (parcel.action) {
            EngineProtocol.EDIT_DELETE -> DocumentEdit.DeleteAnnotations(page, ids)
            EngineProtocol.EDIT_MOVE -> DocumentEdit.MoveAnnotations(page, ids, placementOf(parcel.placement))
            EngineProtocol.EDIT_RESTYLE -> DocumentEdit.RestyleAnnotations(
                page,
                ids,
                color = parcel.color.takeIf { it != NONE },
                opacity = parcel.opacity.takeIf { it != NONE.toFloat() },
            )
            EngineProtocol.EDIT_ERASE -> DocumentEdit.EraseInk(page, pointsOf(parcel.path), parcel.radius)
            EngineProtocol.EDIT_FLATTEN -> DocumentEdit.FlattenAnnotations(page, ids)
            else -> throw IllegalArgumentException("Unknown edit: ${parcel.action}")
        }
    }

    private fun placementOf(floats: FloatArray?): Placement {
        require(floats != null && floats.size == PLACEMENT_FLOATS && floats.all { it.isFinite() }) { "A placement of the wrong shape" }
        val (from, to) = floats.toList().chunked(RECT_FLOATS) { sides ->
            val (left, top) = sides
            val (right, bottom) = sides.drop(2)
            Rect(left, top, right, bottom)
        }
        return Placement(from, to)
    }

    private fun pointsOf(floats: FloatArray?): List<Point> {
        require(floats != null && floats.size % FLOATS_PER_POINT == 0) { "Points of the wrong shape" }
        return floats.toList().chunked(FLOATS_PER_POINT) { (x, y) -> Point(x, y) }
    }

    private fun idsOf(ids: List<AnnotationId>): IntArray = ids.map { it.value }.toIntArray()

    private inline fun parcel(action: Int, fill: AnnotationsEditParcel.() -> Unit) = AnnotationsEditParcel().apply {
        this.action = action
        color = NONE
        opacity = NONE.toFloat()
        fill()
    }
}
