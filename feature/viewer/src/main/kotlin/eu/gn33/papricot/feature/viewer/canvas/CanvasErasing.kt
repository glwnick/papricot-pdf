// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point

/**
 * The eraser of annotate mode (docs/adr/0044-selecting-and-erasing.md), [width] points across: dragged over ink, it takes
 * the strokes it touches whole, or with [partly] only the part of them it touches, on the page it starts on, as
 * [onErase] gets the path it went along when it lifts. The ink of a page is as [annotationsOn] has it. A stylus's other
 * end erases so with any tool.
 */
@Stable
class CanvasErasing(
    val width: Float,
    val partly: Boolean,
    val annotationsOn: (page: Int) -> List<Annotation>?,
    val onErase: (page: Int, path: List<Point>) -> Unit,
) : CanvasTool {
    /** How far from its path the eraser reaches, in points. */
    val radius: Float get() = width / 2
}

/** What the eraser shows while it is dragged: the [path] it went along on a page, and the strokes it takes whole. */
internal class LiveErasing {
    var path: Pair<Int, List<Point>>? by mutableStateOf(null)
    var taken: List<Annotation> by mutableStateOf(emptyList())

    fun clear() {
        path = null
        taken = emptyList()
    }
}

/**
 * One pointer erasing, from its [down] on [page]: along where it goes until it lifts. A finger's is given up by a second
 * finger, for the document to scroll or zoom, and erases nothing.
 */
internal class ErasingGesture private constructor(
    private val down: PointerInputChange,
    private val erasing: CanvasErasing,
    private val place: StrokePlace,
    private val page: Int,
    private val live: LiveErasing,
) : DrawingGesture {
    private var finished = false
    private val path = mutableListOf<Point>()
    private val byStylus = down.type == PointerType.Stylus || down.type == PointerType.Eraser

    override val byFinger: Boolean get() = down.type.isFinger()

    init {
        place.of(down.position)?.let { add(it) }
    }

    override fun follow(event: PointerEvent): Boolean {
        if (byStylus) event.changes.forEach { it.consume() }
        if (!finished && byFinger && event.changes.count { it.pressed } > 1) {
            stop()
            return false
        }
        val change = event.changes.firstOrNull { it.id == down.id } ?: return false
        change.consume()
        if (!finished) {
            for (position in change.points()) place.of(position, path.lastOrNull())?.let { add(it) }
            if (!change.pressed) lift()
        }
        return change.pressed || (byStylus && event.changes.any { it.pressed })
    }

    private fun add(point: Point) {
        if (path.size >= MAX_PATH) return
        path += point
        live.path = page to path.toList()
        if (!erasing.partly) {
            val touched = AnnotationPicking.inkTouched(erasing.annotationsOn(page).orEmpty(), path.takeLast(2), erasing.radius)
            val new = touched.filter { it !in live.taken }
            if (new.isNotEmpty()) live.taken = live.taken + new
        }
    }

    private fun lift() {
        finished = true
        if (path.isNotEmpty()) erasing.onErase(page, path.toList())
        live.clear()
    }

    override fun stop() {
        finished = true
        live.clear()
    }

    companion object {
        /** The gesture from [down] with [erasing], on a page: null off the pages. */
        fun start(
            state: DocumentCanvasState,
            erasing: CanvasErasing,
            pageSizes: List<PageSize>,
            down: PointerInputChange,
            live: LiveErasing,
        ): ErasingGesture? {
            val (page, _) = state.pagePointAt(down.position) ?: return null
            val size = pageSizes.getOrNull(page) ?: return null
            // Steps of a quarter point: the eraser's path needs no more than that.
            val place = StrokePlace(state, page, size, minimumStep = MIN_STEP)
            return ErasingGesture(down, erasing, place, page, live)
        }

        private const val MIN_STEP = 0.25f

        /** Where an eraser's path stops growing, as an edit takes it. */
        private const val MAX_PATH = 10_000
    }
}

/**
 * Draws what [live] erases: the strokes taken whole, marked in [mark], and the eraser's trail, as wide as it reaches, over
 * the pages.
 */
internal fun DrawScope.drawErasing(
    state: DocumentCanvasState,
    erasing: CanvasErasing,
    live: LiveErasing,
    mark: Color,
    filter: ColorFilter?
) {
    val (page, path) = live.path ?: return
    val origin = state.screenPlaceOf(page, Point(0f, 0f)) ?: return
    val scale = state.pointScale(page)
    val offset = Offset(origin.x, origin.y)
    for (taken in live.taken) {
        val content = taken.content
        for (line in content.ink) {
            val stroke = lineThrough(line, offset, scale)
            val width = content.borderWidth * scale + TAKEN_MARGIN.toPx()
            drawPath(stroke, mark, alpha = TAKEN_ALPHA, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
    val trail = lineThrough(path, offset, scale)
    val reach = Stroke(erasing.width * scale, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawPath(trail, Color.Gray, alpha = TRAIL_ALPHA, style = reach, colorFilter = filter)
}

private fun lineThrough(points: List<Point>, origin: Offset, scale: Float): Path {
    val path = Path()
    points.forEachIndexed { index, point ->
        if (index == 0) path.moveTo(origin.x + point.x * scale, origin.y + point.y * scale)
        path.lineTo(origin.x + point.x * scale, origin.y + point.y * scale)
    }
    return path
}

private const val TAKEN_ALPHA = 0.35f

/** How much wider than a stroke the mark on one the eraser takes is. */
private val TAKEN_MARGIN = 6.dp
private const val TRAIL_ALPHA = 0.3f
