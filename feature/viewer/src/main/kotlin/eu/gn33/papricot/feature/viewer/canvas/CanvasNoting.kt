// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect

/** A note in [style] over [bounds] of [page], in points. */
@Immutable
data class PlacedNote(val page: Int, val bounds: Rect, val style: NoteStyle)

/** How far a pointer moves before it drags ([slop]), and how wide a note's touch target is ([touch]), in pixels. */
internal class TapReach(val slop: Float = 0f, val touch: Float = 0f)

/**
 * The note tool of annotate mode (docs/adr/0043-notes.md): a tap on a page places a note in [style] there, [NOTE_SIZE] points wide
 * around the tap and within the page, which [onPlace] gets; a tap on a note already there ([notes]) opens that one instead,
 * as it would while reading. The note being written ([draft]) and the [pending] ones, made into annotations the page
 * images do not show yet, are drawn over the pages, as the note will look.
 */
@Stable
class CanvasNoting(
    val style: NoteStyle,
    val draft: PlacedNote?,
    val pending: List<PlacedNote>,
    val onPlace: (PlacedNote) -> Unit,
) : CanvasTool {
    /** The note placed by a tap [at] a point of [page], of [size]. */
    fun placedAt(page: Int, size: PageSize, at: Point): PlacedNote {
        val side = minOf(NOTE_SIZE, size.width, size.height)
        val left = (at.x - side / 2).coerceIn(0f, size.width - side)
        val top = (at.y - side / 2).coerceIn(0f, size.height - side)
        return PlacedNote(page, Rect(left, top, left + side, top + side), style)
    }

    companion object {
        /** As large as MuPDF draws a note: 16 points. */
        const val NOTE_SIZE: Float = NoteLook.UNITS
    }
}

/**
 * One pointer on the pages with a tool that places something where it taps (a note, a stamp), from its [down] on: a tap
 * runs [onTap], a drag nothing. A finger's is given up by a second finger, for the document to scroll or zoom.
 */
internal class PlacingGesture private constructor(
    private val down: PointerInputChange,
    private val onTap: () -> Unit,
    private val slop: Float,
) : DrawingGesture {
    private var finished = false
    private var dragged = false
    private val byStylus = down.type == PointerType.Stylus

    override val byFinger: Boolean get() = down.type.isFinger()

    override fun follow(event: PointerEvent): Boolean {
        if (byStylus) event.changes.forEach { it.consume() }
        if (!finished && byFinger && event.changes.count { it.pressed } > 1) return false
        val change = event.changes.firstOrNull { it.id == down.id } ?: return false
        change.consume()
        if ((change.position - down.position).getDistance() > slop) dragged = true
        if (!finished && !change.pressed) {
            finished = true
            if (!dragged) onTap()
        }
        return change.pressed || (byStylus && event.changes.any { it.pressed })
    }

    override fun stop() {
        finished = true
    }

    companion object {
        /**
         * The gesture from [down], if [drawing] places notes or stamps and takes its pointer, on a page and not on a note
         * (a tap there opens it, a note's touch target as wide as [reach] says at least); null otherwise. A note is placed
         * where the tap is ([CanvasNoting.placedAt]), a stamp around it.
         */
        fun start(
            state: DocumentCanvasState,
            drawing: CanvasDrawing,
            pageSizes: List<PageSize>,
            down: PointerInputChange,
            reach: TapReach,
        ): PlacingGesture? {
            if (!drawing.draws(down.type)) return null
            val (page, at) = state.pagePointAt(down.position) ?: return null
            val size = pageSizes.getOrNull(page) ?: return null
            if (drawing.noteAt(state, down.position, reach) != null) return null
            val noting = drawing.noting
            val stamping = drawing.stamping
            val tap: () -> Unit = when {
                noting != null -> noting.placedAt(page, size, at).let { placed -> { noting.onPlace(placed) } }
                stamping != null -> { { stamping.onPlace(page, size, at) } }
                else -> return null
            }
            return PlacingGesture(down, tap, reach.slop)
        }
    }
}

/** Draws [noting]'s note being written and those not in the page images yet, through the reading mode's [filter]. */
internal fun DrawScope.drawPlacedNotes(state: DocumentCanvasState, noting: CanvasNoting, filter: ColorFilter?) {
    for (note in noting.pending + listOfNotNull(noting.draft)) {
        val origin = state.screenPlaceOf(note.page, Point(0f, 0f)) ?: continue
        drawNoteAt(note.style, note.bounds, Offset(origin.x, origin.y), state.pointScale(note.page), filter)
    }
}

/**
 * The stamp tool of annotate mode (docs/adr/0046-outline-stamps-flattening.md): a tap on a page gives [onPlace] the page,
 * its size and where on it, in points; a tap on a note opens it instead, as with every tool.
 */
class CanvasStamping(val onPlace: (page: Int, size: PageSize, at: Point) -> Unit) : CanvasTool
