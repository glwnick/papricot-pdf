// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import android.graphics.Matrix
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.InputToolType
import androidx.ink.brush.StockBrushes
import androidx.ink.geometry.MutableVec
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import eu.gn33.papricot.core.model.Point
import androidx.ink.strokes.Stroke as InkStroke

/**
 * The strokes being drawn, shown as the pointer moves by androidx.ink's front-buffered view over the pages
 * (docs/adr/0040-ink.md): the view draws each new piece of a stroke straight to the screen, without waiting for the next
 * frame. A finished stroke goes, as its [InkShape], to the [CanvasDrawing] that started it, which draws it over its page
 * from then on, in the same frame as the view lets it go.
 */
@Stable
class InkLayer {
    /** The view while it is on screen. */
    internal var view: InProgressStrokesView? = null
        private set

    private val started = HashMap<InProgressStrokeId, (InkShape) -> Unit>()

    /** What lies over the canvas, in the window's pixels: the view draws above every window's content, so not there. */
    private val covers = HashMap<Any, Rect>()

    private val finished = object : InProgressStrokesFinishedListener {
        // Drawn by their strokes' owners from this frame on, so the view lets them go now: neither flickers.
        override fun onStrokesFinished(strokes: Map<InProgressStrokeId, InkStroke>) {
            for ((id, stroke) in strokes) started.remove(id)?.invoke(shapeOf(stroke))
            view?.removeFinishedStrokes(strokes.keys)
        }
    }

    /** Starts a stroke from [input] with [brush], drawn through [toView]; when finished, its shape goes to [onFinished]. */
    internal fun start(input: StrokeInput, brush: Brush, toView: Matrix, onFinished: (InkShape) -> Unit): InProgressStrokeId? {
        val view = view ?: return null
        view.maskPath = maskIn(view)
        return view.startStroke(input, brush, toView).also { started[it] = onFinished }
    }

    internal fun add(id: InProgressStrokeId, inputs: MutableStrokeInputBatch) {
        if (inputs.size > 0) view?.addToStroke(inputs, id)
    }

    internal fun finish(id: InProgressStrokeId, input: StrokeInput) {
        view?.finishStroke(input, id)
    }

    /** Gives the stroke up: it leaves the screen, and nothing is made of it. */
    internal fun cancel(id: InProgressStrokeId) {
        started.remove(id)
        view?.cancelStroke(id)
    }

    /** Says that [key] lies over the canvas at [bounds] in the window's pixels, or with null, no longer does. */
    internal fun cover(key: Any, bounds: Rect?) {
        if (bounds == null) covers.remove(key) else covers[key] = bounds
    }

    /** Where [view] must not draw, in its own pixels: under what covers the canvas, as it is when a stroke starts. */
    private fun maskIn(view: View): Path? {
        if (covers.isEmpty()) return null
        val origin = IntArray(2).also(view::getLocationInWindow)
        return Path().apply {
            for (cover in covers.values) {
                addRect(cover.left - origin[0], cover.top - origin[1], cover.right - origin[0], cover.bottom - origin[1], Path.Direction.CW)
            }
        }
    }

    internal fun attach(view: InProgressStrokesView) {
        view.addFinishedStrokesListener(finished)
        this.view = view
    }

    internal fun detach(view: InProgressStrokesView) {
        view.removeFinishedStrokesListener(finished)
        view.cancelUnfinishedStrokes()
        started.clear()
        if (this.view === view) this.view = null
    }
}

/** The view of [layer], over the whole canvas; it takes no touches, which reach the pages and the canvas below it. */
@Composable
internal fun InkOverlay(layer: InkLayer) {
    AndroidView(
        factory = { context ->
            InProgressStrokesView(context).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                // Made ready now, so the first stroke appears as fast as every other.
                eagerInit()
                layer.attach(this)
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .then(PassTouchesOn)
            .semantics { hideFromAccessibility() },
        onRelease = layer::detach,
    )
}

/** Lets the layers under a layout have the touches on it as well: an overlay that only shows something takes none. */
private data object PassTouchesOn : ModifierNodeElement<PassTouchesOnNode>() {
    override fun create() = PassTouchesOnNode()

    override fun update(node: PassTouchesOnNode) = Unit
}

private class PassTouchesOnNode : Modifier.Node(), PointerInputModifierNode {
    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) = Unit

    override fun onCancelPointerInput() = Unit

    override fun sharePointerInputWithSiblings(): Boolean = true
}

/**
 * The brush for a stroke in [style], in points of the page, shown [scale] pixels to a point in [colors]: the pen's width
 * follows a stylus's pressure, the highlighter's stays the same, round as other readers draw ink again. A brush's
 * smallest detail ([Brush.epsilon]) is a tenth of a pixel on screen.
 */
fun brushOf(style: StrokeStyle, scale: Float, colors: PageColors?): Brush {
    val color = colors?.shown(style.color) ?: style.color
    val alpha = (style.opacity.coerceIn(0f, 1f) * BYTE).toInt() shl ALPHA_SHIFT
    val family = if (style.followsPressure) StockBrushes.pressurePen() else StockBrushes.marker()
    return Brush.createWithColorIntArgb(family, alpha or (color and RGB), style.width, EPSILON_PIXELS / scale)
}

/**
 * Turns one pointer's places into stroke inputs, in points of the page [place] puts them on, [scale] pixels to a point on
 * a screen of [dotsPerInch]: its pressure for a stylus, and no two inputs at the same place and time, which androidx.ink
 * refuses. The pointer went down at [down], in [event], where Compose's pointer is the event's pointer that went down.
 */
internal class InkInputs(
    private val down: PointerInputChange,
    event: MotionEvent?,
    private val place: StrokePlace,
    scale: Float,
    dotsPerInch: Float,
) {
    private val toolType = when (down.type) {
        PointerType.Stylus -> InputToolType.STYLUS
        PointerType.Mouse -> InputToolType.MOUSE
        PointerType.Touch -> InputToolType.TOUCH
        else -> InputToolType.UNKNOWN
    }
    private val unitLengthCm = scale / dotsPerInch * CM_PER_INCH
    private val pressured = toolType == InputToolType.STYLUS

    /** The pointer's id in motion events: Compose's own ids are not theirs. */
    private val pointerId = event?.let { it.getPointerId(it.actionIndex) }
    private var last: StrokeInput? = null

    /** How many inputs the stroke has. */
    var count = 0
        private set

    /** The input where the pointer went down, in [event]; null if it is not on the page. */
    fun first(event: MotionEvent?): StrokeInput? = inputsOf(down, event).lastOrNull()

    /** The new inputs [change] brings, in [event]. */
    fun next(change: PointerInputChange, event: MotionEvent?): List<StrokeInput> = inputsOf(change, event)

    /** An input to end the stroke with where it last was, a millisecond on: the pointer lifted without moving. */
    fun again(): StrokeInput {
        val previous = checkNotNull(last) { "A stroke has its first input" }
        return input(previous.x, previous.y, previous.elapsedTimeMillis + 1, previous.pressure).also { last = it }
    }

    private fun inputsOf(change: PointerInputChange, event: MotionEvent?): List<StrokeInput> {
        val index = if (event == null || pointerId == null) -1 else event.findPointerIndex(pointerId)
        val historical = change.historical
        val pressures = if (index >= 0 && event != null && event.historySize == historical.size) {
            FloatArray(historical.size) { event.getHistoricalPressure(index, it) } + event.getPressure(index)
        } else {
            FloatArray(historical.size + 1) { change.pressure }
        }
        val places = historical.map { it.position to it.uptimeMillis } + (change.position to change.uptimeMillis)
        return places.mapIndexedNotNull { at, (position, time) ->
            val point = place.of(position) ?: return@mapIndexedNotNull null
            accept(point, time - down.uptimeMillis, pressures[at])
        }
    }

    private fun accept(point: Point, elapsed: Long, pressure: Float): StrokeInput? {
        val previous = last
        val time = if (previous == null) elapsed.coerceAtLeast(0) else elapsed.coerceAtLeast(previous.elapsedTimeMillis)
        if (previous != null && previous.isAt(point, time)) return null
        return input(point.x, point.y, time, pressure).also {
            last = it
            count++
        }
    }

    private fun input(x: Float, y: Float, time: Long, pressure: Float): StrokeInput {
        // Outside the input's own scope, whose properties share these names.
        val tool = toolType
        val shown = if (pressured) pressure.coerceIn(0f, 1f) else StrokeInput.NO_PRESSURE
        return StrokeInput().also { it.update(x, y, time, tool, unitLengthCm, shown) }
    }
}

private fun StrokeInput.isAt(point: Point, time: Long) = x == point.x && y == point.y && elapsedTimeMillis == time

/** The line and outline of a finished [stroke], in its own coordinates: points of its page. */
fun shapeOf(stroke: InkStroke): InkShape {
    val inputs = stroke.inputs
    val line = List(inputs.size) { index -> inputs.get(index).let { Point(it.x, it.y) } }
    val mesh = stroke.shape
    val vertex = MutableVec()
    val outline = buildList {
        for (group in 0 until mesh.getRenderGroupCount()) {
            for (index in 0 until mesh.getOutlineCount(group)) {
                add(
                    List(mesh.getOutlineVertexCount(group, index)) { at ->
                        mesh.populateOutlinePosition(group, index, at, vertex)
                        Point(vertex.x, vertex.y)
                    },
                )
            }
        }
    }
    return InkShape.of(line, outline)
}

/** A tenth of a pixel: what the eye cannot tell apart. */
private const val EPSILON_PIXELS = 0.1f
private const val CM_PER_INCH = 2.54f
private const val BYTE = 255
private const val ALPHA_SHIFT = 24
private const val RGB = 0xFFFFFF
