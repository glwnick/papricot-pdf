// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import androidx.compose.ui.graphics.drawscope.Stroke as StrokeLine

/**
 * One pointer drawing a shape on [page] from its [down] on (docs/adr/0041-shapes.md). A finger's shape is given up by a
 * second finger, for the document to scroll or zoom; while a stylus draws, other pointers do nothing.
 */
internal sealed class ShapeGesture(
    private val down: PointerInputChange,
    protected val page: Int,
    protected val place: StrokePlace,
    protected val shaping: CanvasShaping,
) : DrawingGesture {
    protected var finished = false
    private val byStylus = down.type == PointerType.Stylus

    override val byFinger: Boolean get() = down.type.isFinger()

    override fun follow(event: PointerEvent): Boolean {
        if (byStylus) event.changes.forEach { it.consume() }
        if (!finished && byFinger && event.changes.count { it.pressed } > 1) return false
        val change = event.changes.firstOrNull { it.id == down.id } ?: return false
        change.consume()
        if (!finished) {
            val at = place.of(change.position)
            if (change.pressed) {
                move(change.position - down.position, at)
            } else {
                finished = true
                lift(at)
            }
        }
        return change.pressed || (byStylus && event.changes.any { it.pressed })
    }

    /** The pointer moved by [moved] on screen from where it went down, to [at] on the page (null if that is not known). */
    protected abstract fun move(moved: Offset, at: Point?)

    /** The pointer lifted at [at] on the page. */
    protected abstract fun lift(at: Point?)

    /** A rectangle, ellipse, line or arrow dragged [from] one corner or end to the other, shown by [live] meanwhile. */
    private class Drag(
        down: PointerInputChange,
        page: Int,
        place: StrokePlace,
        shaping: CanvasShaping,
        private val from: Point,
        private val live: LiveShape,
    ) : ShapeGesture(down, page, place, shaping) {
        private var dragging = false

        override fun move(moved: Offset, at: Point?) {
            if (moved.getDistance() > live.slop) dragging = true
            if (dragging && at != null) live.shape = DrawnShape(page, shaping.kind, listOf(from, at), shaping.style)
        }

        override fun lift(at: Point?) {
            val end = at ?: live.shape?.points?.last()
            live.shape = null
            if (!dragging || end == null) return
            val shape = DrawnShape(page, shaping.kind, listOf(from, end), shaping.style)
            if (shape.content("") != null) shaping.onShape(shape)
        }

        override fun stop() {
            if (!finished) live.shape = null
            finished = true
        }
    }

    /**
     * A corner of a polygon, polyline or cloud being placed where the pointer lifts. Lifting on the first corner closes a
     * closed shape, and on the last one finishes any shape, once each has corners enough: [reach] on screen is close enough.
     */
    private class Corner(
        down: PointerInputChange,
        page: Int,
        place: StrokePlace,
        shaping: CanvasShaping,
        private val reach: Float,
    ) : ShapeGesture(down, page, place, shaping) {
        private val draft = shaping.draft

        override fun move(moved: Offset, at: Point?) {
            if (at != null) draft.placing = at
        }

        override fun lift(at: Point?) {
            val corner = at ?: draft.placing
            draft.placing = null
            if (corner == null) return
            val corners = draft.corners
            val enough = corners.size >= shaping.kind.fewestCorners
            val onFirst = corners.isNotEmpty() && near(corner, corners.first())
            val onLast = corners.isNotEmpty() && near(corner, corners.last())
            when {
                enough && (onLast || (onFirst && shaping.kind.closed)) -> draft.finish(shaping.kind, shaping.style, shaping.onShape)
                // A corner where there is one already adds nothing.
                onLast -> Unit
                else -> corners += corner
            }
        }

        private fun near(a: Point, b: Point): Boolean = Offset(a.x - b.x, a.y - b.y).getDistance() * place.scale <= reach

        override fun stop() {
            if (!finished) draft.placing = null
            finished = true
        }
    }

    companion object {
        /** A shape from [down], if [drawing] takes its pointer and it is on a page; null if not. */
        fun start(
            state: DocumentCanvasState,
            drawing: CanvasDrawing,
            pageSizes: List<PageSize>,
            down: PointerInputChange,
            live: LiveShape,
        ): ShapeGesture? {
            val shaping = drawing.shaping ?: return null
            if (!drawing.draws(down.type)) return null
            val (page, _) = state.pagePointAt(down.position) ?: return null
            val size = pageSizes.getOrNull(page) ?: return null
            val place = StrokePlace(state, page, size, minimumStep = 0f)
            val from = place.of(down.position) ?: return null
            if (!shaping.kind.byCorners) return Drag(down, page, place, shaping, from, live)
            val draft = shaping.draft
            if (draft.page != page) {
                draft.finish(shaping.kind, shaping.style, shaping.onShape)
                draft.startOn(page)
            }
            draft.placing = from
            return Corner(down, page, place, shaping, live.reach)
        }
    }
}

/**
 * Draws [shape] over its page on screen as its annotation will look ([shapeLook]), with the reading mode's [filter] the page
 * has. A shape that has too few corners to be one yet is drawn as the line through them.
 */
internal fun DrawScope.drawShape(state: DocumentCanvasState, shape: DrawnShape, filter: ColorFilter?) {
    val content = shape.content("") ?: shape.takeIf { it.points.distinct().size >= 2 }?.let {
        AnnotationContent(
            kind = AnnotationKind.PolyLine,
            bounds = strokeBounds(it.points, it.style.width),
            color = it.style.color,
            opacity = it.style.opacity,
            borderWidth = it.style.width,
            vertices = it.points,
        )
    } ?: return
    val origin = state.screenPlaceOf(shape.page, Point(0f, 0f)) ?: return
    drawLook(content, origin, state.pointScale(shape.page), filter)
}

/**
 * Draws the shape annotation with [content] as it looks once written ([shapeLook]), its points [scale] pixels each from
 * [origin], with [filter].
 */
fun DrawScope.drawLook(content: AnnotationContent, origin: Offset, scale: Float, filter: ColorFilter? = null) {
    val look = shapeLook(content)
    val line = StrokeLine(
        width = look.width * scale,
        miter = MITER_LIMIT,
        cap = StrokeCap.Butt,
        join = if (look.beveled) StrokeJoin.Bevel else StrokeJoin.Miter,
    )
    val color = content.color?.let { Color(OPAQUE or it) }
    val fill = content.interiorColor?.let { Color(OPAQUE or it) }
    for (figure in look.figures) {
        val path = figure.path(origin, scale)
        if (figure.filled && fill != null) drawPath(path, fill, alpha = content.opacity, colorFilter = filter)
        if (figure.stroked && color != null) drawPath(path, color, alpha = content.opacity, style = line, colorFilter = filter)
    }
}

/**
 * Marks the corners of [draft], a [shaping] shape being drawn corner by corner: a dot on each, and a ring round the first
 * once tapping it closes the shape. Marks for the hand, not part of the shape: drawn in the shape's color as it is.
 */
internal fun DrawScope.drawCorners(state: DocumentCanvasState, shaping: CanvasShaping) {
    val draft = shaping.draft
    val page = draft.page ?: return
    val origin = state.screenPlaceOf(page, Point(0f, 0f)) ?: return
    val scale = state.pointScale(page)
    val color = Color(OPAQUE or shaping.style.color)
    val line = StrokeLine(width = CORNER_LINE.toPx())
    draft.corners.forEachIndexed { index, corner ->
        val center = Offset(origin.x + corner.x * scale, origin.y + corner.y * scale)
        drawCircle(Color.White, CORNER_DOT.toPx(), center)
        drawCircle(color, CORNER_DOT.toPx(), center, style = line)
        val closes = index == 0 && shaping.kind.closed && draft.corners.size >= shaping.kind.fewestCorners
        if (closes) drawCircle(color, CORNER_RING.toPx(), center, style = line)
    }
}

private fun Figure.path(origin: Offset, scale: Float): Path {
    fun Point.x() = origin.x + x * scale
    fun Point.y() = origin.y + y * scale
    return Path().apply {
        for (step in steps) {
            when (step) {
                is PathStep.MoveTo -> moveTo(step.to.x(), step.to.y())
                is PathStep.LineTo -> lineTo(step.to.x(), step.to.y())
                is PathStep.CubicTo ->
                    cubicTo(step.control1.x(), step.control1.y(), step.control2.x(), step.control2.y(), step.to.x(), step.to.y())
                PathStep.Close -> close()
            }
        }
    }
}

/** PDF's miter limit, which MuPDF's appearances keep. */
private const val MITER_LIMIT = 10f
private val CORNER_DOT = 4.dp
private val CORNER_RING = 10.dp
private val CORNER_LINE = 1.5.dp
private const val OPAQUE = -0x1000000
