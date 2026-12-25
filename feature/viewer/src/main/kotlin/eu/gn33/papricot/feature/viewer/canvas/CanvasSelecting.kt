// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.placed

/**
 * Annotations of [page] being moved by [placement] to where they are drawn ([contents]), until the page images show them
 * there.
 */
@Immutable
class MovedAnnotations(val page: Int, val contents: List<AnnotationContent>, val placement: Placement)

/**
 * The select tool of annotate mode (docs/adr/0044-selecting-and-erasing.md): a tap on an annotation selects it, and a
 * drag from where there is none draws a lasso that selects those whose middle it rounds, on the page it starts on; the
 * [selection] is moved, and resized, by dragging its frame and handles, which [changes] places; it selects every new
 * selection, null for none. The annotations of a page are as [annotationsOn] has them. The selection's [menu] is shown by
 * it, but not while [live] shows it being dragged or a lasso being drawn. With [onlyFrame], pointers take hold of the
 * selection alone, and everywhere else do what they do without a tool: scroll, and fill in fields
 * (docs/adr/0058-placing-signatures.md).
 */
@Stable
class CanvasSelecting(
    val selection: AnnotationSelection?,
    val annotationsOn: (page: Int) -> List<Annotation>?,
    val changes: SelectionChanges,
    val menu: @Composable () -> Unit = {},
    val live: LiveSelecting = LiveSelecting(),
    val onlyFrame: Boolean = false,
) : CanvasTool

/**
 * What the select tool changes: which annotations are selected, and where they are. What a tap or a lasso takes is
 * decided by the page's annotations as they are once read, which may be after the pointer lifted.
 */
interface SelectionChanges {
    /**
     * A tap at [at] on [page], reaching [reach] points: selects the annotation drawn there; where there is none, nothing,
     * unless it was [onFrame], the selection's.
     */
    fun tap(page: Int, at: Point, reach: Float, onFrame: Boolean)

    /** Selects the annotations of [page] whose middle the lasso through [corners] rounds. */
    fun lasso(page: Int, corners: List<Point>)

    /** Moves [selection] by [placement]. */
    fun place(selection: AnnotationSelection, placement: Placement)
}

/**
 * What the select tool shows besides the selection: while a pointer is down, the lasso being drawn or the selection's frame
 * where it is dragged to, and what was moved, until the pages show it there.
 */
class LiveSelecting {
    /** The annotations moved and drawn where they go, while the pages still show them where they were. */
    val moved: MutableList<MovedAnnotations> = mutableStateListOf()

    /** The lasso's page and its corners, in points. */
    var lasso: Pair<Int, List<Point>>? by mutableStateOf(null)

    /** The selection's box as dragged so far. */
    var dragged: Rect? by mutableStateOf(null)

    /** Whether a pointer drags the selection or draws a lasso. */
    val isBusy: Boolean get() = lasso != null || dragged != null

    fun clear() {
        lasso = null
        dragged = null
    }
}

/**
 * One pointer with the select tool, from its [down] on [page] at [start] in points, found on screen through [place]: a
 * tap selects, a drag draws a lasso or, from the selection's frame, moves or resizes it. A finger's is given up by a
 * second finger, for the document to scroll or zoom.
 */
internal class SelectingGesture private constructor(
    private val down: PointerInputChange,
    private val selecting: CanvasSelecting,
    private val place: StrokePlace,
    private val page: Int,
    private val start: Point,
    private val reach: TapReach,
) : DrawingGesture {
    private val live = selecting.live

    /** What of the selection's frame the pointer took hold of; null if none. */
    private val handle = selecting.selection?.takeIf { it.page == page }?.let {
        SelectionFrame.handleAt(it, start, reach.touch / 2 / place.scale)
    }

    private var finished = false
    private var dragging = false
    private val corners = mutableListOf(start)
    private val byStylus = down.type == PointerType.Stylus

    override val byFinger: Boolean get() = down.type.isFinger()

    override fun follow(event: PointerEvent): Boolean {
        if (byStylus) event.changes.forEach { it.consume() }
        if (!finished && byFinger && event.changes.count { it.pressed } > 1) {
            stop()
            return false
        }
        val change = event.changes.firstOrNull { it.id == down.id } ?: return false
        change.consume()
        if (!finished) {
            if ((change.position - down.position).getDistance() > reach.slop) dragging = true
            val at = place.of(change.position)
            if (dragging && at != null) drag(at)
            if (!change.pressed) lift(at)
        }
        return change.pressed || (byStylus && event.changes.any { it.pressed })
    }

    private fun drag(at: Point) {
        val selection = selecting.selection
        if (handle != null && selection != null) {
            val free = SelectionFrame.dragged(selection.box, handle, at.x - start.x, at.y - start.y, place.size)
            live.dragged = if (selection.keepsShape) SelectionFrame.inShape(selection.box, handle, free, place.size) else free
        } else {
            if (at != corners.last()) corners += at
            live.lasso = page to corners.toList()
        }
    }

    private fun lift(at: Point?) {
        finished = true
        val selection = selecting.selection
        val dragged = live.dragged
        when {
            !dragging -> selecting.changes.tap(page, at ?: start, reach.touch / 2 / place.scale, onFrame = handle != null)
            handle != null && selection != null && dragged != null -> if (dragged != selection.box) {
                selecting.changes.place(selection, Placement(selection.box, dragged))
            }
            else -> selecting.changes.lasso(page, corners.toList())
        }
        live.clear()
    }

    override fun stop() {
        finished = true
        live.clear()
    }

    companion object {
        /** The gesture from [down], if [drawing] selects and takes its pointer, on a page or the selection's frame: null otherwise. */
        fun start(
            state: DocumentCanvasState,
            drawing: CanvasDrawing,
            pageSizes: List<PageSize>,
            down: PointerInputChange,
            reach: TapReach,
        ): SelectingGesture? {
            val selecting = drawing.selecting ?: return null
            if (!drawing.draws(down.type)) return null
            val selection = selecting.selection
            // A handle reaches a little beyond its page's edge, where the pointer finds no page.
            val (page, at) = selection?.let { framePointAt(state, it, down.position) } ?: state.pagePointAt(down.position) ?: return null
            val size = pageSizes.getOrNull(page) ?: return null
            val gesture = SelectingGesture(down, selecting, StrokePlace(state, page, size, minimumStep = 0f), page, at, reach)
            return gesture.takeIf { !selecting.onlyFrame || it.handle != null }
        }

        /** The point of [selection]'s page at [position], wherever it is; null when that page is not laid out. */
        private fun framePointAt(state: DocumentCanvasState, selection: AnnotationSelection, position: Offset): Pair<Int, Point>? {
            val origin = state.screenPlaceOf(selection.page, Point(0f, 0f)) ?: return null
            val scale = state.pointScale(selection.page)
            val at = Point((position.x - origin.x) / scale, (position.y - origin.y) / scale)
            val box = selection.box
            val slack = FRAME_SLACK / scale
            val near = at.x >= box.left - slack && at.x <= box.right + slack && at.y >= box.top - slack && at.y <= box.bottom + slack
            return if (near) selection.page to at else null
        }

        /** How far outside its box, in pixels, a pointer still takes hold of a selection's frame: a touch target's half. */
        private const val FRAME_SLACK = 72f
    }
}

/** Draws [selection]'s frame where it is dragged to, with its annotations at their new place while it is dragged. */
private fun DrawScope.drawSelected(
    state: DocumentCanvasState,
    selecting: CanvasSelecting,
    selection: AnnotationSelection,
    frame: Color,
    look: PreviewLook,
) {
    val origin = state.screenPlaceOf(selection.page, Point(0f, 0f)) ?: return
    val offset = Offset(origin.x, origin.y)
    val scale = state.pointScale(selection.page)
    val dragged = selecting.live.dragged
    if (dragged != null) {
        val placement = Placement(selection.box, dragged)
        val contents = selecting.annotationsOn(selection.page).orEmpty().filter { it.id in selection.ids }.map { it.content }
        for (content in contents) drawPreview(content.placed(placement), Moving(selection.page, placement, offset, scale), look)
    }
    val handles = FrameHandle.entries.filter { selection.canResize && it != FrameHandle.Move && (it.isCorner || !selection.keepsShape) }
    drawFrame(dragged ?: selection.box, offset, scale, frame, handles)
}

/**
 * Draws [selecting]'s selection: what is being moved where it goes, the frame where it is dragged to with the
 * annotations at their new place, the handles where it resizes, and the lasso being drawn, in [frame] color.
 */
internal fun DrawScope.drawSelecting(state: DocumentCanvasState, selecting: CanvasSelecting, frame: Color, look: PreviewLook) {
    val live = selecting.live
    for (moved in live.moved) {
        val origin = state.screenPlaceOf(moved.page, Point(0f, 0f)) ?: continue
        val offset = Offset(origin.x, origin.y)
        for (content in moved.contents) drawPreview(
            content,
            Moving(moved.page, moved.placement, offset, state.pointScale(moved.page)),
            look
        )
    }
    selecting.selection?.let { drawSelected(state, selecting, it, frame, look) }
    val (page, corners) = live.lasso ?: return
    val origin = state.screenPlaceOf(page, Point(0f, 0f)) ?: return
    val scale = state.pointScale(page)
    val path = Path()
    corners.forEachIndexed { index, point ->
        val x = origin.x + point.x * scale
        val y = origin.y + point.y * scale
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(path, frame.copy(alpha = LASSO_FILL))
    drawPath(path, frame, style = Stroke(width = LINE.toPx(), pathEffect = dashes(), join = StrokeJoin.Round, cap = StrokeCap.Round))
}

/** A selection's frame around [box] of a page at [origin], [scale] pixels a point: dashed, with the [handles] to resize by. */
private fun DrawScope.drawFrame(box: Rect, origin: Offset, scale: Float, color: Color, handles: List<FrameHandle>) {
    val gap = GAP.toPx()
    val topLeft = Offset(origin.x + box.left * scale - gap, origin.y + box.top * scale - gap)
    val size = Size(box.width * scale + 2 * gap, box.height * scale + 2 * gap)
    drawRect(color, topLeft, size, style = Stroke(width = LINE.toPx(), pathEffect = dashes()))
    val side = HANDLE.toPx()
    for (handle in handles) {
        val at = handle.on(box)
        // On the frame, which stands off the box by the gap.
        val x = origin.x + at.x * scale + gap * sign(handle.left, handle.right)
        val y = origin.y + at.y * scale + gap * sign(handle.top, handle.bottom)
        val corner = Offset(x - side / 2, y - side / 2)
        drawRect(Color.White, corner, Size(side, side))
        drawRect(color, corner, Size(side, side), style = Stroke(width = LINE.toPx()))
    }
}

private fun sign(low: Boolean, high: Boolean): Float = when {
    low == high -> 0f
    low -> -1f
    else -> 1f
}

private fun DrawScope.dashes() = PathEffect.dashPathEffect(floatArrayOf(DASH.toPx(), DASH.toPx()))

/**
 * How what is being moved is drawn: in a reading mode's colors, through [filter], and what only the engine can draw as the
 * page images show it, by [images].
 */
internal class PreviewLook(val filter: ColorFilter?, val images: MovedImages)

/** What moves on [page] by [placement], the page being at [origin] on screen, [scale] pixels a point. */
private class Moving(val page: Int, val placement: Placement, val origin: Offset, val scale: Float)

/**
 * [content] of a page as it will look at its new place, where [moving] takes it, over the page images that still show it
 * at its old one: shapes and ink as they are drawn, a note as its icon, and the rest as the page's images show them.
 */
private fun DrawScope.drawPreview(content: AnnotationContent, moving: Moving, look: PreviewLook) {
    val origin = moving.origin
    val scale = moving.scale
    val filter = look.filter
    val color = Color(OPAQUE or (content.color ?: 0))
    when (content.kind) {
        AnnotationKind.Square, AnnotationKind.Circle, AnnotationKind.Line, AnnotationKind.Polygon, AnnotationKind.PolyLine ->
            drawLook(content, origin, scale, filter)
        AnnotationKind.Ink -> for (line in content.ink) {
            val path = Path()
            line.forEachIndexed { index, point ->
                if (index == 0) path.moveTo(origin.x + point.x * scale, origin.y + point.y * scale)
                path.lineTo(origin.x + point.x * scale, origin.y + point.y * scale)
            }
            val width = maxOf(content.borderWidth, 1f) * scale
            drawPath(
                path,
                color,
                alpha = content.opacity,
                style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round),
                colorFilter = filter
            )
        }
        AnnotationKind.Text -> {
            val style = NoteStyle(content.icon.takeIf { it in NoteIcon.entries } ?: NoteIcon.Note, content.color ?: 0, content.opacity)
            drawNoteAt(style, content.bounds, origin, scale, filter)
        }
        else -> {
            val box = content.bounds
            val topLeft = Offset(origin.x + box.left * scale, origin.y + box.top * scale)
            val drawn = with(look.images) { drawMoved(moving.page, moving.placement, box) }
            if (!drawn) drawRect(color, topLeft, Size(box.width * scale, box.height * scale), alpha = PREVIEW_FILL, colorFilter = filter)
        }
    }
}

private const val OPAQUE = -0x1000000
private const val LASSO_FILL = 0.08f
private const val PREVIEW_FILL = 0.3f
private val LINE = 1.5.dp
private val DASH = 4.dp
private val GAP = 4.dp
private val HANDLE = 10.dp
