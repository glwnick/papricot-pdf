// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import androidx.compose.ui.graphics.drawscope.Stroke as StrokeLine

/**
 * How a stroke is drawn: in [color], opaque RGB (`0xRRGGBB`), [width] points wide, with [opacity] from 0 to 1; with
 * [followsPressure], wider where a stylus presses harder, as a pen.
 */
data class StrokeStyle(val color: Int, val width: Float, val opacity: Float, val followsPressure: Boolean = false)

/** A finished stroke on [page], its [shape] in points from the page's top left, drawn in [style]. */
class Stroke(val page: Int, val shape: InkShape, val style: StrokeStyle)

/** What was drawn and is being made into annotations, drawn over the pages until their images show it. */
class PendingDrawings(
    val strokes: List<Stroke> = emptyList(),
    val marks: List<MarkedText> = emptyList(),
    val shapes: List<DrawnShape> = emptyList(),
)

/**
 * Drawing on the pages (docs/adr/0038-annotate-mode.md, docs/adr/0040-ink.md): a stylus, and unless [stylusOnly] a finger
 * or a mouse too, draws a stroke in [style] on the page it starts on, kept within that page. Two fingers scroll and zoom
 * as they do when reading: a second finger on a finger's stroke gives the stroke up. While a stylus draws, every other
 * pointer is a hand resting on the screen and does nothing, and a stylus that comes down during a finger's stroke takes
 * its place. A finished stroke goes to [onStroke]; what is [pending], finished but not yet in the page images, is drawn
 * over them until it is.
 * With a [tool], the same pointers do what it does instead.
 * What is [existing] on the pages is reached whatever the tool: a tap on one of its notes opens it, but with the select
 * tool or the eraser, and a drag from one draws (docs/adr/0043-notes.md); a stylus's other end erases with its eraser
 * (docs/adr/0044-selecting-and-erasing.md).
 */
@Stable
class CanvasDrawing(
    val style: StrokeStyle,
    val stylusOnly: Boolean,
    val pending: PendingDrawings,
    val onStroke: (Stroke) -> Unit,
    val tool: CanvasTool? = null,
    val existing: Existing? = null,
) {
    /** The annotations on the pages: their [notes], and the [eraser] a stylus's other end erases them with. */
    @Immutable
    class Existing(val notes: DocumentNotes, val eraser: CanvasErasing)

    /** The notes of the pages, opened by a tap. */
    val notes: DocumentNotes? get() = existing?.notes

    /** What a stylus's other end erases with. */
    val eraser: CanvasErasing? get() = existing?.eraser

    /** The tool that marks text, if it is that (docs/adr/0039-text-markup.md). */
    val marking: CanvasMarking? get() = tool as? CanvasMarking

    /** The tool that draws shapes, if it is that (docs/adr/0041-shapes.md). */
    val shaping: CanvasShaping? get() = tool as? CanvasShaping

    /** The tool that writes text boxes, if it is that (docs/adr/0042-text-boxes.md). */
    val typing: CanvasTyping? get() = tool as? CanvasTyping

    /** The tool that places notes, if it is that (docs/adr/0043-notes.md). */
    val noting: CanvasNoting? get() = tool as? CanvasNoting

    /** The tool that places stamps, if it is that (docs/adr/0046-outline-stamps-flattening.md). */
    val stamping: CanvasStamping? get() = tool as? CanvasStamping

    /** The tool that selects annotations, if it is that (docs/adr/0044-selecting-and-erasing.md). */
    val selecting: CanvasSelecting? get() = tool as? CanvasSelecting

    /** The eraser, if it is the tool (docs/adr/0044-selecting-and-erasing.md). */
    val erasing: CanvasErasing? get() = tool as? CanvasErasing

    /** The note on the page at [position] on screen, within half of [reach]'s touch target; null if none is. */
    internal fun noteAt(state: DocumentCanvasState, position: Offset, reach: TapReach): NoteThread? {
        val (page, at) = state.pagePointAt(position) ?: return null
        return notes?.noteAt(page, at, reach.touch / 2 / state.pointScale(page))
    }

    /** Whether a pointer of [type] draws, rather than scrolling. */
    fun draws(type: PointerType): Boolean = when (type) {
        PointerType.Stylus -> true
        // A pointer that does not say what it is (Android 9's input command, some touch screens) is a finger.
        PointerType.Touch, PointerType.Mouse, PointerType.Unknown -> !stylusOnly
        // The other end of a stylus erases.
        PointerType.Eraser -> eraser != null
        else -> false
    }
}

/** Draws strokes on the pages of [state] with the pointers [drawing] takes, shown live by [ink]; nothing without [drawing]. */
@Composable
internal fun Modifier.drawStrokes(
    state: DocumentCanvasState,
    drawing: CanvasDrawing?,
    ink: InkLayer,
    touches: TouchRecord,
    pageSizes: List<PageSize>,
    colors: PageColors?,
    renderer: PageRenderer<ImageBitmap>,
): Modifier {
    if (drawing == null) return this
    val current by rememberUpdatedState(drawing)
    val sizes by rememberUpdatedState(pageSizes)
    val currentColors by rememberUpdatedState(colors)
    val mark = rememberLiveMark(drawing.marking)
    val view = LocalView.current
    val dotsPerInch = LocalResources.current.displayMetrics.xdpi
    val filter = remember(colors) { colors?.let { ColorFilter.colorMatrix(ColorMatrix(it.matrix())) } }
    val look = remember(state, renderer, colors, filter) { PreviewLook(filter, MovedImages(state, renderer, colors, filter)) }
    val live = remember(state, ink, mark, view) { Live(ink, mark, view, dotsPerInch, { currentColors }, { sizes }) }
    val frame = onPaperColor()
    val taken = onPaperErrorColor()
    return pointerInput(state, live) { drawStrokes(state, { current }, live, touches) }
        .drawWithContent {
            drawContent()
            val pending = current.pending
            for (stroke in pending.strokes) drawStroke(state, stroke, filter)
            for (marked in pending.marks) drawMark(state, marked, filter)
            for (shape in pending.shapes) drawShape(state, shape, filter)
            mark.draw(this, state, filter)
            live.shape.shape?.let { drawShape(state, it, filter) }
            current.shaping?.let { shaping ->
                shaping.draft.shape(shaping.kind, shaping.style)?.let { drawShape(state, it, filter) }
                drawCorners(state, shaping)
            }
            current.typing?.let { drawPlacing(state, it, live.typing, filter) }
            current.noting?.let { drawPlacedNotes(state, it, filter) }
            current.selecting?.let { drawSelecting(state, it, frame, look) }
            (current.erasing ?: current.eraser)?.let { drawErasing(state, it, live.erasing, taken, frame) }
        }
}

/**
 * What draws: strokes through [ink], marks on text through [mark], shapes being dragged through [shape], for pointers on
 * [view], a screen of [dotsPerInch], on pages of [pageSizes] in [colors].
 */
private class Live(
    val ink: InkLayer,
    val mark: LiveMark,
    val view: View,
    val dotsPerInch: Float,
    val colors: () -> PageColors?,
    val pageSizes: () -> List<PageSize>,
) {
    val shape = LiveShape()
    val typing = LiveTyping()
    val erasing = LiveErasing()

    /** How far a pointer moves before it drags, and how wide a note's touch target is. */
    var reach = TapReach()
}

/** Takes the pointers [drawing] draws with before anything else on the canvas sees them, so the document stays still. */
private suspend fun PointerInputScope.drawStrokes(
    state: DocumentCanvasState,
    drawing: () -> CanvasDrawing,
    live: Live,
    touches: TouchRecord,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
    live.shape.slop = viewConfiguration.touchSlop
    live.shape.reach = CORNER_REACH.toPx()
    live.typing.slop = viewConfiguration.touchSlop
    live.reach = TapReach(viewConfiguration.touchSlop, MIN_TOUCH.toPx())
    val start = { pointer: PointerInputChange, event: PointerEvent -> startDrawing(state, drawing(), live, pointer, event) }
    val first = awaitFirstDrawing(state, drawing(), live, down, start) ?: return@awaitEachGesture
    var gesture: DrawingGesture = first
    touches.isDrawing = true
    currentEvent.changes.forEach { it.consume() }
    try {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            // A stylus coming down while a finger draws: the finger was a hand resting on the screen.
            val stylus = if (gesture.byFinger) event.changes.firstOrNull(::isStylusDown) else null
            val following = when {
                // Given up, by the system finding a palm or by the window: what was not finished goes, in finally.
                event.cancels() -> false
                stylus == null -> gesture.follow(event)
                else -> {
                    gesture.stop()
                    event.changes.forEach { it.consume() }
                    start(stylus, event)?.also { gesture = it } != null
                }
            }
            if (!following) break
        }
    } finally {
        touches.isDrawing = false
        gesture.stop()
    }
}

/** What [drawing] draws from [pointer] on, if it draws with it: a shape, a mark on text or a stroke. */
private fun startDrawing(
    state: DocumentCanvasState,
    drawing: CanvasDrawing,
    live: Live,
    pointer: PointerInputChange,
    event: PointerEvent,
): DrawingGesture? = when {
    pointer.type == PointerType.Eraser -> drawing.eraser?.let { ErasingGesture.start(state, it, live.pageSizes(), pointer, live.erasing) }
    drawing.erasing != null -> drawing.erasing?.takeIf { drawing.draws(pointer.type) }?.let {
        ErasingGesture.start(state, it, live.pageSizes(), pointer, live.erasing)
    }
    drawing.selecting != null -> SelectingGesture.start(state, drawing, live.pageSizes(), pointer, live.reach)
    drawing.typing != null -> TypingGesture.start(state, drawing, live.pageSizes(), pointer, live.typing)
    drawing.noting != null || drawing.stamping != null -> PlacingGesture.start(state, drawing, live.pageSizes(), pointer, live.reach)
    drawing.shaping != null -> ShapeGesture.start(state, drawing, live.pageSizes(), pointer, live.shape)
    drawing.marking != null -> MarkGesture.start(state, drawing, live.pageSizes(), pointer, live.mark)
    else -> StrokeGesture.start(state, drawing, pointer, event, live)
}

/**
 * The gesture that draws from [down] on, as [start] makes it; null if every pointer lifted without drawing.
 * A pointer that does not draw, such as a hand resting on the screen with "Stylus only", leaves room for a stylus.
 * Compose takes a gesture back when its first pointer changes kind, as when a stylus lifts from under a resting hand, and
 * gives the pointers left down again as new: such a hand moves nothing until it lifts.
 */
private suspend fun AwaitPointerEventScope.awaitDrawing(
    down: PointerInputChange,
    start: (PointerInputChange, PointerEvent) -> DrawingGesture?,
): DrawingGesture? {
    val leftover = !currentEvent.isDown()
    var event = currentEvent
    var first = if (leftover) null else start(down, event)
    while (first == null) {
        if (leftover) event.changes.forEach { it.consume() }
        event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.changes.none { it.pressed }) return null
        first = event.changes.firstOrNull(::isStylusDown)?.let { start(it, event) }
    }
    return first
}

/**
 * The gesture that draws from [down] on, as [start] makes it; null if none does. A pointer that comes down on a note
 * leaves it to the note, which opens on a tap, unless it drags: then it draws from where it dragged to.
 */
private suspend fun AwaitPointerEventScope.awaitFirstDrawing(
    state: DocumentCanvasState,
    drawing: CanvasDrawing,
    live: Live,
    down: PointerInputChange,
    start: (PointerInputChange, PointerEvent) -> DrawingGesture?,
): DrawingGesture? {
    // The select tool selects a note rather than opening it, and the eraser goes over it.
    val opensNotes = drawing.selecting == null && drawing.erasing == null && down.type != PointerType.Eraser
    val onNote = opensNotes && currentEvent.isDown() && drawing.draws(down.type) && drawing.noteAt(state, down.position, live.reach) != null
    if (!onNote) return awaitDrawing(down, start)
    val dragged = awaitDragFrom(down, live.reach.slop) ?: return null
    return start(dragged, currentEvent)
}

/**
 * The change of [down]'s pointer once it moves further than [slop]; null if it lifts first, another pointer comes down
 * (to scroll or zoom), or something else takes the gesture. Consumes nothing, so a note under it sees the tap.
 */
private suspend fun AwaitPointerEventScope.awaitDragFrom(down: PointerInputChange, slop: Float): PointerInputChange? {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        val moved = (change.position - down.position).getDistance() > slop
        when {
            !change.pressed || change.isConsumed || event.changes.count { it.pressed } > 1 -> return null
            moved -> return change
        }
    }
}

/** A pointer drawing on the canvas. */
internal interface DrawingGesture {
    /** Whether a finger draws, which a stylus coming down replaces. */
    val byFinger: Boolean

    /** Follows the pointer through [event]; false once the gesture is over for drawing. */
    fun follow(event: PointerEvent): Boolean

    /** The pointer left: what was not finished is given up. */
    fun stop()
}

/** One pointer drawing a stroke, from its [down] on, through [inputs] into stroke [id] of [ink]. */
private class StrokeGesture(
    private val down: PointerInputChange,
    private val inputs: InkInputs,
    private val ink: InkLayer,
    private val id: InProgressStrokeId,
) : DrawingGesture {
    private var finished = false
    private val byStylus = down.type == PointerType.Stylus

    override val byFinger: Boolean get() = down.type.isFinger()

    /**
     * A second finger on a finger's stroke gives it up, for the document to scroll or zoom; so does the system, when it
     * finds a touch was a palm. A stroke as long as an annotation can be ends there, and the pointer moves nothing else
     * until it lifts; after a stylus's stroke, nothing moves until every pointer has lifted.
     */
    override fun follow(event: PointerEvent): Boolean {
        if (byStylus) {
            event.changes.forEach { it.consume() }
            if (finished) return event.changes.any { it.pressed }
        }
        val change = ownChange(event) ?: return false
        if (!finished) draw(change, event.motionEvent)
        return change.pressed || (byStylus && event.changes.any { it.pressed })
    }

    /** This pointer's change in [event]; null when the stroke is given up, for a second finger or a palm. */
    private fun ownChange(event: PointerEvent): PointerInputChange? {
        if (!finished && byFinger && event.changes.count { it.pressed } > 1) return null
        val change = event.changes.firstOrNull { it.id == down.id } ?: return null
        change.consume()
        // The system says, as the pointer lifts, that it was a palm all along.
        val palm = !change.pressed && event.motionEvent?.isCanceled() == true
        return change.takeUnless { palm && !finished }
    }

    private fun draw(change: PointerInputChange, motion: MotionEvent?) {
        val added = inputs.next(change, motion)
        if (!change.pressed || inputs.count >= MAX_STROKE_INPUTS) finish(added) else ink.add(id, batchOf(added))
    }

    /** Ends the stroke with [added], the last of them ending it. */
    private fun finish(added: List<StrokeInput>) {
        finished = true
        ink.add(id, batchOf(added.dropLast(1)))
        ink.finish(id, added.lastOrNull() ?: inputs.again())
    }

    override fun stop() {
        if (!finished) ink.cancel(id)
        finished = true
    }

    companion object {
        /**
         * A stroke from [down] in [event], if [drawing] takes its pointer and it is on a page; null if not. Asks [live]'s
         * view for every place the pointer passes as it happens, rather than once a frame, so the stroke keeps up.
         */
        fun start(
            state: DocumentCanvasState,
            drawing: CanvasDrawing,
            down: PointerInputChange,
            event: PointerEvent,
            live: Live
        ): StrokeGesture? {
            if (!drawing.draws(down.type)) return null
            val (page, _) = state.pagePointAt(down.position) ?: return null
            val size = live.pageSizes().getOrNull(page) ?: return null
            val origin = state.screenPlaceOf(page, Point(0f, 0f)) ?: return null
            val scale = state.pointScale(page)
            val motion = event.motionEvent
            val inputs = InkInputs(down, motion, StrokePlace(state, page, size, minimumStep = 0f), scale, live.dotsPerInch)
            val first = inputs.first(motion) ?: return null
            val toView = Matrix().apply {
                setScale(scale, scale)
                postTranslate(origin.x, origin.y)
            }
            val style = drawing.style
            val onStroke = drawing.onStroke
            val id = live.ink.start(first, brushOf(style, scale, live.colors()), toView) { shape ->
                onStroke(Stroke(page, shape, style))
            } ?: return null
            if (motion != null) live.view.requestUnbufferedDispatch(motion)
            return StrokeGesture(down, inputs, live.ink, id)
        }

        private fun batchOf(inputs: List<StrokeInput>) = MutableStrokeInputBatch().apply { inputs.forEach { add(it) } }
    }
}

/** Where a pointer is, in points of the page a stroke is on, kept within that page. */
internal class StrokePlace(
    private val state: DocumentCanvasState,
    private val page: Int,
    val size: PageSize,
    private val minimumStep: Float,
) {
    /** Screen pixels a point of the page is wide now. */
    val scale: Float get() = state.pointScale(page)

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

/** What the pointers that draw do instead of drawing strokes. */
sealed interface CanvasTool

/** Whether a pointer of this type is a finger, as far as anyone can tell. */
internal fun PointerType.isFinger() = this == PointerType.Touch || this == PointerType.Unknown

internal fun PointerInputChange.points(): List<Offset> = historical.map { it.position } + position

/**
 * Draws [stroke] on screen with the reading mode's [filter] the page has: as its outline, filled, the way its annotation
 * looks once written; a stroke without one, as a line through its points.
 */
private fun DrawScope.drawStroke(state: DocumentCanvasState, stroke: Stroke, filter: ColorFilter?) {
    val origin = state.screenPlaceOf(stroke.page, Point(0f, 0f)) ?: return
    val scale = state.pointScale(stroke.page)
    val color = Color(OPAQUE or stroke.style.color)
    val path = Path()
    val outline = stroke.shape.outline
    if (outline.isNotEmpty()) {
        path.fillType = PathFillType.NonZero
        for (shape in outline) {
            shape.forEachIndexed { index, point ->
                val x = origin.x + point.x * scale
                val y = origin.y + point.y * scale
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
        }
        drawPath(path, color, alpha = stroke.style.opacity, colorFilter = filter)
        return
    }
    val points = stroke.shape.line
    if (points.isEmpty()) return
    points.forEachIndexed { index, point ->
        val x = origin.x + point.x * scale
        val y = origin.y + point.y * scale
        if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    // A dot, where the stroke never moved: a line of no length with round ends.
    if (points.size == 1) path.lineTo(origin.x + points[0].x * scale, origin.y + points[0].y * scale)
    drawPath(
        path,
        color,
        alpha = stroke.style.opacity,
        style = StrokeLine(width = stroke.style.width * scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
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

/** How close to a corner of a shape a tap is on it: half a touch target. */
private val CORNER_REACH = 24.dp

/**
 * The most inputs a stroke has, 40 seconds of drawing with a stylus at 240 samples a second: its line and outline stay
 * within what one annotation holds.
 */
private const val MAX_STROKE_INPUTS = 10_000
