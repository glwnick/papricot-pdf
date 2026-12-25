// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Immutable
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.canMove
import eu.gn33.papricot.core.model.canResize
import kotlin.math.abs

/**
 * Annotations selected on [page] (docs/adr/0044-selecting-and-erasing.md): [ids] in the page's order, in a [box] around
 * them all, which moves them if every one [canMove], and resizes them if every one [canResize]. Stamps, signatures among
 * them, are resized by the corners alone, and keep their proportions ([keepsShape]).
 */
@Immutable
data class AnnotationSelection(
    val page: Int,
    val ids: List<AnnotationId>,
    val box: Rect,
    val canMove: Boolean,
    val canResize: Boolean,
    val keepsShape: Boolean = false,
) {
    companion object {
        /** [annotations] of [page] selected; null for none. */
        fun of(page: Int, annotations: List<Annotation>): AnnotationSelection? {
            val box = AnnotationPicking.boundsOf(annotations.map { it.content }) ?: return null
            val kinds = annotations.map { it.content.kind }
            return AnnotationSelection(
                page,
                annotations.map { it.id },
                box,
                kinds.all { it.canMove },
                kinds.all { it.canResize },
                keepsShape = kinds.any { it == AnnotationKind.Stamp },
            )
        }
    }
}

/** What a pointer takes hold of on a selection's frame: the whole of it, to move it, or a side or corner, to resize it. */
enum class FrameHandle(val left: Boolean, val top: Boolean, val right: Boolean, val bottom: Boolean) {
    Move(true, true, true, true),
    TopLeft(true, true, false, false),
    Top(false, true, false, false),
    TopRight(false, true, true, false),
    Right(false, false, true, false),
    BottomRight(false, false, true, true),
    Bottom(false, false, false, true),
    BottomLeft(true, false, false, true),
    Left(true, false, false, false),
    ;

    /** Where on [box] this handle is drawn; the middle for [Move]. */
    fun on(box: Rect): Point {
        val x = when {
            left == right -> (box.left + box.right) / 2
            left -> box.left
            else -> box.right
        }
        val y = when {
            top == bottom -> (box.top + box.bottom) / 2
            top -> box.top
            else -> box.bottom
        }
        return Point(x, y)
    }

    val isCorner: Boolean get() = (left || right) && (top || bottom) && this != Move
}

/** How a selection's frame is taken hold of and dragged, in points of its page. */
internal object SelectionFrame {
    /** The smallest a box is resized to, in points, on each side that has a size. */
    const val MIN_SIDE: Float = 4f

    /**
     * What a pointer at [point] takes hold of on [selection]'s frame, its handles reaching [reach] points: a handle of a
     * selection that resizes, else the box itself if it moves; corners before sides. Where a box is too small for its
     * handles to keep apart, only its corners are handles, and inside it the box moves. Null outside the frame.
     */
    fun handleAt(selection: AnnotationSelection, point: Point, reach: Float): FrameHandle? {
        val box = selection.box
        val small = selection.keepsShape || box.width < SMALL_HANDLES * reach || box.height < SMALL_HANDLES * reach
        // Inside a small box that moves, the box is taken, not a handle.
        val movesInside = small && selection.canMove && within(box, point, 0f)
        val grabbed = if (selection.canResize && !movesInside) handleNear(box, point, reach, cornersOnly = small) else null
        return grabbed ?: FrameHandle.Move.takeIf { selection.canMove && within(box, point, reach) }
    }

    /** The handle of [box] within [reach] of [point], corners first; only corners if [cornersOnly]. */
    private fun handleNear(box: Rect, point: Point, reach: Float, cornersOnly: Boolean): FrameHandle? =
        FrameHandle.entries.filter { it != FrameHandle.Move && (it.isCorner || !cornersOnly) }
            .sortedByDescending { it.isCorner }
            .firstOrNull { handle ->
                val at = handle.on(box)
                abs(point.x - at.x) <= reach && abs(point.y - at.y) <= reach
            }

    /** Whether [point] is within [reach] of [box]. */
    private fun within(box: Rect, point: Point, reach: Float): Boolean =
        point.x in box.left - reach..box.right + reach && point.y in box.top - reach..box.bottom + reach

    /**
     * [box] dragged by [handle] [dx] and [dy] points, kept within a page of [size]: moved whole, or with the handle's sides
     * moved, never past each other nor closer than [MIN_SIDE] where the box has a size there.
     */
    fun dragged(box: Rect, handle: FrameHandle, dx: Float, dy: Float, size: PageSize): Rect {
        if (handle == FrameHandle.Move) {
            val x = dx.coerceIn(-box.left, size.width - box.right)
            val y = dy.coerceIn(-box.top, size.height - box.bottom)
            return Rect(box.left + x, box.top + y, box.right + x, box.bottom + y)
        }
        val minWidth = if (box.width > 0f) minOf(MIN_SIDE, box.width) else 0f
        val minHeight = if (box.height > 0f) minOf(MIN_SIDE, box.height) else 0f
        val left = if (handle.left) (box.left + dx).coerceIn(0f, box.right - minWidth) else box.left
        val right = if (handle.right) (box.right + dx).coerceIn(box.left + minWidth, size.width) else box.right
        val top = if (handle.top) (box.top + dy).coerceIn(0f, box.bottom - minHeight) else box.top
        val bottom = if (handle.bottom) (box.bottom + dy).coerceIn(box.top + minHeight, size.height) else box.bottom
        return Rect(left, top, right, bottom)
    }

    /**
     * [free], [box] [dragged] by [handle], in [box]'s proportions: as large as the longer way it was dragged, within a page of
     * [size]; [free] itself for a box only moved, or without a size.
     */
    fun inShape(box: Rect, handle: FrameHandle, free: Rect, size: PageSize): Rect {
        if (!handle.isCorner || box.width <= 0f || box.height <= 0f) return free
        val roomAcross = if (handle.left) box.right else size.width - box.left
        val roomDown = if (handle.top) box.bottom else size.height - box.top
        val scale = maxOf(free.width / box.width, free.height / box.height)
            .coerceAtMost(minOf(roomAcross / box.width, roomDown / box.height))
        val width = box.width * scale
        val height = box.height * scale
        val left = if (handle.left) box.right - width else box.left
        val top = if (handle.top) box.bottom - height else box.top
        return Rect(left, top, left + width, top + height)
    }

    /** A box smaller than this many handle reaches across keeps only its corners as handles. */
    private const val SMALL_HANDLES = 3f
}
