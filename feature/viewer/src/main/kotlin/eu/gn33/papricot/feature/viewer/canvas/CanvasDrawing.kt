// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import androidx.compose.ui.graphics.drawscope.Stroke as StrokeLine

/** How a stroke is drawn: in [color], opaque RGB (`0xRRGGBB`), [width] points wide, with [opacity] from 0 to 1. */
data class StrokeStyle(val color: Int, val width: Float, val opacity: Float)

/** A stroke on [page], through [points], in points from the page's top left, drawn in [style]. */
class Stroke(val page: Int, val points: List<Point>, val style: StrokeStyle)

/**
 * Drawing on the pages (docs/adr/0038-annotate-mode.md): a stylus, and unless [stylusOnly] a finger or a mouse too, draws a
 * stroke in [style] on the page it starts on, kept within that page. Two fingers scroll and zoom as they do when reading:
 * a second finger on a finger's stroke gives the stroke up. A finished stroke goes to [onStroke]; [pending] strokes,
 * finished but not yet in the page images, are drawn over them until they are, and so are [pendingMarks].
 * With [marking], the same pointers mark text instead (docs/adr/0039-text-markup.md).
 */
@Stable
class CanvasDrawing(
    val style: StrokeStyle,
    val stylusOnly: Boolean,
    val pending: List<Stroke>,
    val onStroke: (Stroke) -> Unit,
    val marking: CanvasMarking? = null,
    val pendingMarks: List<MarkedText> = emptyList(),
) {
    /** Whether a pointer of [type] draws, rather than scrolling. */
    fun draws(type: PointerType): Boolean = when (type) {
        PointerType.Stylus -> true
        // A pointer that does not say what it is (Android 9's input command, some touch screens) is a finger.
        PointerType.Touch, PointerType.Mouse, PointerType.Unknown -> !stylusOnly
        // The other end of a stylus erases, once there is an eraser.
        else -> false
    }
}

/** Draws strokes on the pages of [state] with the pointers [drawing] takes; nothing without [drawing]. */
@Composable
internal fun Modifier.drawStrokes(
    state: DocumentCanvasState,
    drawing: CanvasDrawing?,
    touches: TouchRecord,
    pageSizes: List<PageSize>,
    colors: PageColors?,
): Modifier {
    if (drawing == null) return this
    val current by rememberUpdatedState(drawing)
    val sizes by rememberUpdatedState(pageSizes)
    val live = remember(state) { LiveStroke() }
    val mark = rememberLiveMark(drawing.marking)
    val filter = remember(colors) { colors?.let { ColorFilter.colorMatrix(ColorMatrix(it.matrix())) } }
    return pointerInput(state, live, mark) { drawStrokes(state, { current }, { sizes }, Live(live, mark), touches) }
        .drawWithContent {
            drawContent()
            for (stroke in current.pending) drawStroke(state, stroke.page, stroke.points, stroke.style, filter)
            for (marked in current.pendingMarks) drawMark(state, marked, filter)
            live.draw(this, state, filter)
            mark.draw(this, state, filter)
        }
}

/** What is being drawn: a [stroke], or a [mark] on text. */
private class Live(val stroke: LiveStroke, val mark: LiveMark)

/** The stroke being drawn. Its points change in place; [version] tells the screen to draw it again. */
private class LiveStroke {
    var page = 0
    var style = StrokeStyle(0, 1f, 1f)
    val points = ArrayList<Point>()
    var isDrawing = false
    var version by mutableIntStateOf(0)

    fun start(page: Int, style: StrokeStyle) {
        this.page = page
        this.style = style
        points.clear()
        isDrawing = true
        version++
    }

    fun add(point: Point) {
        points.add(point)
        version++
    }

    fun stop() {
        isDrawing = false
        points.clear()
        version++
    }

    fun draw(scope: DrawScope, state: DocumentCanvasState, filter: ColorFilter?) {
        val _ = version
        if (isDrawing) scope.drawStroke(state, page, points, style, filter)
    }
}

/** Takes the pointers [drawing] draws with before anything else on the canvas sees them, so the document stays still. */
private suspend fun PointerInputScope.drawStrokes(
    state: DocumentCanvasState,
    drawing: () -> CanvasDrawing,
    pageSizes: () -> List<PageSize>,
    live: Live,
    touches: TouchRecord,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
    val gesture = when (drawing().marking) {
        null -> StrokeGesture.start(state, drawing(), pageSizes(), down, live.stroke)
        else -> MarkGesture.start(state, drawing(), pageSizes(), down, live.mark)
    } ?: return@awaitEachGesture
    touches.isDrawing = true
    down.consume()
    try {
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
        } while (gesture.follow(event))
    } finally {
        touches.isDrawing = false
        gesture.stop()
    }
}

/** A pointer drawing on the canvas. */
internal interface DrawingGesture {
    /** Follows the pointer through [event]; false once the gesture is over for drawing. */
    fun follow(event: PointerEvent): Boolean

    /** The pointer left: what was not finished is given up. */
    fun stop()
}

/** One pointer drawing a stroke on [page], from its [down] on, into [live]. */
private class StrokeGesture(
    private val down: PointerInputChange,
    private val page: Int,
    private val place: StrokePlace,
    private val drawing: CanvasDrawing,
    private val live: LiveStroke,
) : DrawingGesture {
    private var finished = false

    /**
     * A second finger on a finger's stroke gives it up, for the document to scroll or zoom; a stroke as long as an
     * annotation can be ends there, and the pointer moves nothing else until it lifts.
     */
    override fun follow(event: PointerEvent): Boolean {
        if (!finished && down.type.isFinger() && event.changes.count { it.pressed } > 1) return false
        val change = event.changes.firstOrNull { it.id == down.id } ?: return false
        change.consume()
        if (!finished) {
            for (point in change.points()) place.of(point, after = live.points.lastOrNull())?.let(live::add)
            if (!change.pressed || live.points.size >= MAX_STROKE_POINTS) finish()
        }
        return change.pressed
    }

    private fun finish() {
        finished = true
        drawing.onStroke(Stroke(page, live.points.toList(), drawing.style))
        live.stop()
    }

    override fun stop() = live.stop()

    companion object {
        /** A stroke from [down], if [drawing] takes its pointer and it is on a page; null if not. */
        fun start(
            state: DocumentCanvasState,
            drawing: CanvasDrawing,
            pageSizes: List<PageSize>,
            down: PointerInputChange,
            live: LiveStroke,
        ): StrokeGesture? {
            if (!drawing.draws(down.type)) return null
            val (page, _) = state.pagePointAt(down.position) ?: return null
            val size = pageSizes.getOrNull(page) ?: return null
            val place = StrokePlace(state, page, size, minimumStep = 1f / state.pointScale(page))
            live.start(page, drawing.style)
            place.of(down.position)?.let(live::add)
            return StrokeGesture(down, page, place, drawing, live)
        }
    }
}

/** Where a pointer is, in points of the page a stroke is on, kept within that page. */
internal class StrokePlace(
    private val state: DocumentCanvasState,
    private val page: Int,
    private val size: PageSize,
    private val minimumStep: Float,
) {
    /** The point at [position] on screen; null if it is closer to [after] than a pixel on screen, so it adds nothing. */
    fun of(position: Offset, after: Point? = null): Point? {
        val origin = state.screenPlaceOf(page, Point(0f, 0f)) ?: return null
        val scale = state.pointScale(page)
        val point = Point(
            ((position.x - origin.x) / scale).coerceIn(0f, size.width),
            ((position.y - origin.y) / scale).coerceIn(0f, size.height),
        )
        if (after != null && Offset(point.x - after.x, point.y - after.y).getDistance() < minimumStep) return null
        return point
    }
}

/** Every place the pointer passed since the last event, the last one included. */
/** Whether a pointer of this type is a finger, as far as anyone can tell. */
internal fun PointerType.isFinger() = this == PointerType.Touch || this == PointerType.Unknown

internal fun PointerInputChange.points(): List<Offset> = historical.map { it.position } + position

/** Draws a stroke of [page] through [points] on screen, in [style], with the reading mode's [filter] the page has. */
private fun DrawScope.drawStroke(state: DocumentCanvasState, page: Int, points: List<Point>, style: StrokeStyle, filter: ColorFilter?) {
    if (points.isEmpty()) return
    val origin = state.screenPlaceOf(page, Point(0f, 0f)) ?: return
    val scale = state.pointScale(page)
    val path = Path()
    points.forEachIndexed { index, point ->
        val x = origin.x + point.x * scale
        val y = origin.y + point.y * scale
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    // A dot, where the stroke never moved: a line of no length with round ends.
    if (points.size == 1) path.lineTo(origin.x + points[0].x * scale, origin.y + points[0].y * scale)
    drawPath(
        path,
        Color(OPAQUE or style.color),
        alpha = style.opacity,
        style = StrokeLine(width = style.width * scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
        colorFilter = filter,
    )
}

/** The bounds of a stroke of [width] points through [points]. */
internal fun strokeBounds(points: List<Point>, width: Float): Rect {
    val half = width / 2
    return Rect(
        points.minOf { it.x } - half,
        points.minOf { it.y } - half,
        points.maxOf { it.x } + half,
        points.maxOf { it.y } + half,
    )
}

private const val OPAQUE = -0x1000000

/** The most points a stroke has: what one annotation holds. */
private const val MAX_STROKE_POINTS = AnnotationContent.MAX_POINTS
