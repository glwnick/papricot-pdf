// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.os.ParcelFileDescriptor
import androidx.ink.brush.InputToolType
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.feature.viewer.canvas.Stroke
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.brushOf
import eu.gn33.papricot.feature.viewer.canvas.content
import eu.gn33.papricot.feature.viewer.canvas.shapeOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import androidx.ink.strokes.Stroke as InkStroke

/**
 * A stroke as it is drawn while drawing and the ink annotation written from it, drawn by the engine from a saved file,
 * cover the same pixels at zoom 1, give or take one (docs/adr/0040-ink.md).
 */
@RunWith(AndroidJUnit4::class)
class InkMatchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)
    private val saved = File(instrumentation.targetContext.cacheDir, "ink-match.pdf")

    @After
    fun cleanUp() {
        engine.close()
        saved.delete()
    }

    @Test
    fun aPenStrokeThatAStylusPressesHarderAndLighterMatches() = runTest {
        checkMatch(StrokeStyle(BLUE, width = 6f, opacity = 1f, followsPressure = true), InputToolType.STYLUS)
    }

    @Test
    fun aFingersPenStrokeMatches() = runTest {
        checkMatch(StrokeStyle(BLUE, width = 3f, opacity = 1f, followsPressure = true), InputToolType.TOUCH)
    }

    @Test
    fun aSeeThroughHighlighterStrokeMatches() = runTest {
        checkMatch(StrokeStyle(YELLOW, width = 16f, opacity = 0.4f), InputToolType.STYLUS)
    }

    private suspend fun checkMatch(style: StrokeStyle, tool: InputToolType) {
        val stroke = InkStroke(brushOf(style, scale = 1f, colors = null), wave(tool))
        val shown = drawnByInk(stroke)
        val content = Stroke(PAGE.value, shapeOf(stroke), style).content(author = "")
        engine.openOrFail(smoke()).use { session ->
            val _ = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, content)).added)
            val descriptor = ParcelFileDescriptor.open(
                saved,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            )
            // The session owns the file it saved into, and closes it.
            val _ = session.save(FileDescriptorFile(saved.name, descriptor.fileDescriptor, descriptor))
        }
        val written = engine.openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { drawnByEngine(it) }
        val color = style.color
        assertWithMessage("pixels the stroke covers on screen but not in the file").that(uncovered(shown, written, color, style)).isEmpty()
        assertWithMessage("pixels the stroke covers in the file but not on screen").that(uncovered(written, shown, color, style)).isEmpty()
    }

    /**
     * A wave from left to right in the white space below the smoke page's box, as [tool] would draw it: pressed lightly,
     * then hard, then lightly again with a stylus.
     */
    private fun wave(tool: InputToolType): MutableStrokeInputBatch {
        val batch = MutableStrokeInputBatch()
        for (step in 0..STEPS) {
            val along = step / STEPS.toFloat()
            val pressure = if (tool == InputToolType.STYLUS) (sin(along * PI).toFloat() * 0.9f + 0.1f) else StrokeInput.NO_PRESSURE
            val input = StrokeInput.create(
                x = LEFT + along * WIDTH,
                y = MIDDLE + sin(along * 3 * PI).toFloat() * AMPLITUDE,
                elapsedTimeMillis = step * MILLIS_PER_STEP,
                toolType = tool,
                strokeUnitLengthCm = CM_PER_POINT,
                pressure = pressure,
            )
            val _ = batch.add(input)
        }
        return batch
    }

    /** [stroke] drawn by ink on white paper the page's size, as the canvas draws it while drawing at zoom 1. */
    private suspend fun drawnByInk(stroke: InkStroke): Pixels {
        val size = engine.openOrFail(smoke()).use { it.pageSize(PAGE) }
        val bitmap = Bitmap.createBitmap(size.width.toInt(), size.height.toInt(), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(WHITE)
        CanvasStrokeRenderer.create().draw(Canvas(bitmap), stroke, Matrix())
        val pixels = Pixels(bitmap.width, bitmap.height) { x, y -> bitmap.getPixel(x, y) }
        bitmap.recycle()
        return pixels
    }

    private suspend fun drawnByEngine(session: DocumentSession): Pixels =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), 1f)).use { page ->
            Pixels(page.width, page.height) { x, y -> page.argbAt(x, y) }
        }

    /**
     * The pixels [from] covers with the stroke, at least half, of which [to] covers nothing within one pixel: covered
     * there at least a quarter, so an edge that falls between two pixels counts on both sides.
     */
    private fun uncovered(from: Pixels, to: Pixels, color: Int, style: StrokeStyle): List<String> = buildList {
        for (y in TOP until BOTTOM) {
            for (x in (LEFT - MARGIN).toInt() until (LEFT + WIDTH + MARGIN).toInt()) {
                if (from.coverage(x, y, color, style.opacity) < HALF) continue
                val near = (-1..1).any { dy -> (-1..1).any { dx -> to.coverage(x + dx, y + dy, color, style.opacity) >= QUARTER } }
                if (!near) add("($x, $y)")
            }
        }
    }

    private fun smoke() = ByteArraySource("smoke.pdf", instrumentation.context.assets.open(SmokeDocument.ASSET).use { it.readBytes() })

    /** Opaque pixels of an image [width] by [height]. */
    private class Pixels(val width: Int, val height: Int, at: (x: Int, y: Int) -> Int) {
        private val colors = IntArray(width * height) { at(it % width, it / width) }

        /** How much of the pixel at [x], [y] a stroke in [color] at [opacity] covers over white, from 0 to 1. */
        fun coverage(x: Int, y: Int, color: Int, opacity: Float): Float {
            if (x !in 0 until width || y !in 0 until height) return 0f
            val pixel = colors[y * width + x]
            // The channel the color darkens most tells best how much of it there is.
            val shift = (0..16 step 8).maxBy { BYTE - (color ushr it and BYTE) }
            val full = (BYTE - (color ushr shift and BYTE)) * opacity
            return (BYTE - (pixel ushr shift and BYTE)) / max(full, 1f)
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val BLUE = 0x1565C0
        const val YELLOW = 0xFFD600
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BYTE = 0xFF
        const val HALF = 0.5f
        const val QUARTER = 0.25f

        /** Below the smoke page's green box, where the paper is white, as in the engine's own ink test. */
        const val LEFT = 100f
        const val WIDTH = 200f
        const val MIDDLE = 515f
        const val AMPLITUDE = 20f
        const val MARGIN = 20f
        const val TOP = 480
        const val BOTTOM = 550
        const val STEPS = 120
        const val MILLIS_PER_STEP = 4L

        /** A point is 1/72 inch. */
        const val CM_PER_POINT = 2.54f / 72f
    }
}
