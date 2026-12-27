// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import androidx.compose.ui.graphics.drawscope.Stroke as StrokeLine

/** Text marked on [page] as [kind] over [quads], drawn in [style] (its width unused) until the page images show it. */
class MarkedText(val page: Int, val kind: AnnotationKind, val quads: List<Quad>, val style: StrokeStyle)

/**
 * Marking text (docs/adr/0039-text-markup.md): the pointers that draw mark the text of [texts] they pass over, from where
 * they went down to where they are, on the page they went down on, as [kind] in [style]. A finished mark goes to [onMark].
 */
@Stable
class CanvasMarking(
    val kind: AnnotationKind,
    val style: StrokeStyle,
    val texts: PageTextSource,
    val onMark: (MarkedText) -> Unit,
) : CanvasTool

/** A pointer's way over the text of [page], from [from] to [to] in its points. */
internal data class MarkDrag(val page: Int, val from: Point, val to: Point)

/**
 * The mark being made: the pointer's [drag] and the marked text it means, [shown] once that page's text is read. A
 * finished drag is marked once, even when the next one starts before its text is read.
 */
internal class LiveMark {
    var drag: MarkDrag? by mutableStateOf(null)
    var shown: MarkedText? by mutableStateOf(null)
    val finished = Channel<MarkDrag>(Channel.UNLIMITED)

    /** The pointer lifted at the end of [drag]: it stays shown until it is marked. */
    fun finish(drag: MarkDrag) {
        this.drag = drag
        val _ = finished.trySend(drag)
    }

    fun draw(scope: DrawScope, state: DocumentCanvasState, filter: ColorFilter?) {
        shown?.let { scope.drawMark(state, it, filter) }
    }
}

/** The mark being made with [marking], if any; it shows the text marked so far, and marks it as the pointer lifts. */
@Composable
internal fun rememberLiveMark(marking: CanvasMarking?): LiveMark {
    val live = remember { LiveMark() }
    val current by rememberUpdatedState(marking)
    LaunchedEffect(live) {
        launch {
            for (drag in live.finished) {
                current?.let { marking -> marked(marking, drag)?.let(marking.onMark) }
                if (live.drag === drag) live.drag = null
            }
        }
        snapshotFlow { live.drag }.collect { drag ->
            val marking = current
            live.shown = if (drag == null || marking == null) null else marked(marking, drag)
        }
    }
    return live
}

/** The text [drag] passes over, marked with [marking]; null if it passes over none. */
private suspend fun marked(marking: CanvasMarking, drag: MarkDrag): MarkedText? {
    val text = marking.texts.textOf(drag.page) ?: return null
    val start = text.offsetAt(drag.from)
    val end = text.offsetAt(drag.to)
    if (start == end) return null
    val quads = text.areas(min(start, end), max(start, end))
    return if (quads.isEmpty()) null else MarkedText(drag.page, marking.kind, quads, marking.style)
}

/** One pointer marking text on [page], from its [down] at [from] on, into [live]. */
internal class MarkGesture private constructor(
    private val down: PointerInputChange,
    private val page: Int,
    private val place: StrokePlace,
    private val from: Point,
    private val live: LiveMark,
) : DrawingGesture {
    private var finished = false

    override val byFinger: Boolean get() = down.type.isFinger()

    /** A second finger on a finger's mark gives it up, for the document to scroll or zoom. */
    override fun follow(event: PointerEvent): Boolean {
        if (!finished && down.type.isFinger() && event.changes.count { it.pressed } > 1) return false
        val change = event.changes.firstOrNull { it.id == down.id } ?: return false
        change.consume()
        if (!finished) {
            val drag = place.of(change.position)?.let { MarkDrag(page, from, it) } ?: live.drag
            if (change.pressed) {
                live.drag = drag
            } else {
                finished = true
                drag?.let(live::finish)
            }
        }
        return change.pressed
    }

    override fun stop() {
        if (!finished) live.drag = null
    }

    companion object {
        /** Marking from [down], if [drawing] takes its pointer and it is on a page; null if not. */
        fun start(
            state: DocumentCanvasState,
            drawing: CanvasDrawing,
            pageSizes: List<PageSize>,
            down: PointerInputChange,
            live: LiveMark,
        ): MarkGesture? {
            if (!drawing.draws(down.type)) return null
            val (page, _) = state.pagePointAt(down.position) ?: return null
            val size = pageSizes.getOrNull(page) ?: return null
            val place = StrokePlace(state, page, size, minimumStep = 0f)
            val from = place.of(down.position) ?: return null
            live.drag = MarkDrag(page, from, from)
            return MarkGesture(down, page, place, from, live)
        }
    }
}

/** What MuPDF draws for a mark over a quad: an [Area] to fill, or a [Line] through points. */
internal sealed interface MarkShape {
    val points: List<Point>

    data class Area(override val points: List<Point>) : MarkShape

    /** A line [width] points wide. */
    data class Line(override val points: List<Point>, val width: Float) : MarkShape
}

/**
 * The shape MuPDF gives a mark of [kind] over [quad] in its appearance stream (`pdf-appearance.c`), as Acrobat draws it: a
 * highlight fills the quad; an underline and a strikeout are lines 1/7 and 3/7 of the way up from the bottom; a squiggly
 * line zigzags along the bottom, up to 1/7 and down again every 1/7 of the quad's height. Lines are 1/16 of the height wide.
 * A mark for redaction is a frame, one point wide.
 */
internal fun markShape(kind: AnnotationKind, quad: Quad): MarkShape {
    val height = hypot(quad.upperLeft.x - quad.lowerLeft.x, quad.upperLeft.y - quad.lowerLeft.y)
    val width = height / LINE_WIDTH_PARTS
    return when (kind) {
        AnnotationKind.Underline -> MarkShape.Line(quad.lineAt(UNDERLINE_HEIGHT), width)
        AnnotationKind.StrikeOut -> MarkShape.Line(quad.lineAt(STRIKEOUT_HEIGHT), width)
        AnnotationKind.Squiggly -> MarkShape.Line(quad.zigzag(height), width)
        AnnotationKind.Redact -> with(quad) { MarkShape.Line(listOf(lowerLeft, upperLeft, upperRight, lowerRight, lowerLeft), 1f) }
        else -> MarkShape.Area(listOf(quad.lowerLeft, quad.upperLeft, quad.upperRight, quad.lowerRight))
    }
}

/** A line along the quad, [up] of the way from its bottom to its top. */
private fun Quad.lineAt(up: Float) = listOf(lerp(lowerLeft, upperLeft, up), lerp(lowerRight, upperRight, up))

private fun Quad.zigzag(height: Float): List<Point> {
    val length = hypot(lowerRight.x - lowerLeft.x, lowerRight.y - lowerLeft.y)
    val points = mutableListOf(lowerLeft)
    var along = 0f
    var up = true
    while (along < length && height > 0f) {
        along += height / SQUIGGLE_PARTS
        val bottom = lerp(lowerLeft, lowerRight, along / length)
        points += if (up) lerp(bottom, lerp(upperLeft, upperRight, along / length), SQUIGGLE_HEIGHT) else bottom
        up = !up
    }
    return points
}

private fun lerp(from: Point, to: Point, t: Float) = Point(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t)

/**
 * Draws [mark] over its page on screen as MuPDF will draw it, with the reading mode's [filter] the page has: a highlight
 * multiplies the page's colors, as its appearance stream does, and the lines are drawn over them.
 */
internal fun DrawScope.drawMark(state: DocumentCanvasState, mark: MarkedText, filter: ColorFilter?) {
    val origin = state.screenPlaceOf(mark.page, Point(0f, 0f)) ?: return
    val scale = state.pointScale(mark.page)
    val color = Color(OPAQUE or mark.style.color)
    for (quad in mark.quads) {
        val shape = markShape(mark.kind, quad)
        val path = Path()
        shape.points.forEachIndexed { index, point ->
            val x = origin.x + point.x * scale
            val y = origin.y + point.y * scale
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        when (shape) {
            is MarkShape.Area -> {
                path.close()
                drawPath(path, color, alpha = mark.style.opacity, colorFilter = filter, blendMode = BlendMode.Multiply)
            }
            is MarkShape.Line -> drawPath(
                path,
                color,
                alpha = mark.style.opacity,
                style = StrokeLine(shape.width * scale),
                colorFilter = filter
            )
        }
    }
}

private const val OPAQUE = -0x1000000
private const val LINE_WIDTH_PARTS = 16f
private const val UNDERLINE_HEIGHT = 1 / 7f
private const val STRIKEOUT_HEIGHT = 3 / 7f
private const val SQUIGGLE_PARTS = 7f
private const val SQUIGGLE_HEIGHT = 1 / 7f
