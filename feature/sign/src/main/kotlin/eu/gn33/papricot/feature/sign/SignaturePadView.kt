// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.withMatrix
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke

/**
 * The pad a signature is drawn on (docs/adr/0057-signature-vault.md): androidx.ink draws the stroke under the finger or
 * stylus as it moves, as annotate mode does (docs/adr/0040-ink.md), and finished strokes are drawn below it. Strokes are
 * kept in dp around the pad's middle, so they stay where they were when the screen turns, made smaller only on a pad too
 * small for them. One pointer draws at a time; a stylus takes over from a finger or a resting hand.
 */
internal class SignaturePadView(context: Context) : FrameLayout(context), InProgressStrokesFinishedListener {
    private val live = InProgressStrokesView(context)
    private val finished = StrokesView(context)
    private var pointer: Int? = null
    private var stroke: InProgressStrokeId? = null

    /** The strokes on the pad. */
    var strokes: List<Stroke> = emptyList()
        set(value) {
            field = value
            finished.invalidate()
        }

    var color: Int = 0
    var onDrawn: (Stroke) -> Unit = {}

    init {
        addView(finished)
        addView(live)
        live.addFinishedStrokesListener(this)
        live.eagerInit()
        // Its label is this view's own, as Compose hands what is in the view over to Android as it is; the layers say nothing.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        for (layer in listOf(finished, live)) layer.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    /** From the strokes' coordinates to the pad's pixels. */
    private fun toPad(): Matrix {
        val density = resources.displayMetrics.density
        val scale = minOf(density, width / PAD_WIDTH_DP, height / PAD_HEIGHT_DP)
        return Matrix().apply {
            setScale(scale, scale)
            postTranslate(width / 2f, height / 2f)
        }
    }

    // Drawing has no click of its own: the pad's label tells TalkBack users to type or import instead.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> if (pointer == null || event.isStylus(index)) {
                giveUp(event)
                start(event, index)
            }
            MotionEvent.ACTION_MOVE -> withStroke { id, pointer -> live.addToStroke(event, pointer, id) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(index) == pointer) {
                if (event.flags and MotionEvent.FLAG_CANCELED != 0) giveUp(event) else finish(event)
            }
            MotionEvent.ACTION_CANCEL -> giveUp(event)
        }
        return true
    }

    private fun start(event: MotionEvent, index: Int) {
        parent.requestDisallowInterceptTouchEvent(true)
        requestUnbufferedDispatch(event)
        val toStrokes = Matrix()
        if (!toPad().invert(toStrokes)) return
        val brush = Brush.createWithColorIntArgb(StockBrushes.pressurePen(), color or OPAQUE, PEN_DP, EPSILON_DP)
        val id = event.getPointerId(index)
        pointer = id
        stroke = live.startStroke(event, id, brush, toStrokes)
    }

    private fun finish(event: MotionEvent) = withStroke { id, pointer ->
        live.finishStroke(event, pointer, id)
        forget()
    }

    private fun giveUp(event: MotionEvent) = withStroke { id, _ ->
        live.cancelStroke(id, event)
        forget()
    }

    private fun forget() {
        pointer = null
        stroke = null
    }

    private inline fun withStroke(act: (InProgressStrokeId, Int) -> Unit) {
        act(stroke ?: return, pointer ?: return)
    }

    override fun onStrokesFinished(strokes: Map<InProgressStrokeId, Stroke>) {
        for (stroke in strokes.values) {
            // On the pad at once, so nothing flickers; the list given to it then says the same.
            this.strokes += stroke
            onDrawn(stroke)
        }
        live.removeFinishedStrokes(strokes.keys)
    }

    private fun MotionEvent.isStylus(index: Int) = getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS

    private inner class StrokesView(context: Context) : View(context) {
        private val renderer = CanvasStrokeRenderer.create()

        override fun onDraw(canvas: Canvas) {
            val toPad = toPad()
            canvas.withMatrix(toPad) { for (stroke in strokes) renderer.draw(this, stroke, toPad) }
        }
    }

    private companion object {
        /** What always fits on the pad, in dp: a pad on a phone upright. */
        const val PAD_WIDTH_DP = 320f
        const val PAD_HEIGHT_DP = 160f
        const val PEN_DP = 3f
        const val EPSILON_DP = 0.05f
    }
}

/** This stroke drawn again in [color], as opaque as it was. */
internal fun Stroke.inColor(color: Int): Stroke = copy(brush.copyWithColorIntArgb(color or OPAQUE))

private const val OPAQUE = -0x1000000
