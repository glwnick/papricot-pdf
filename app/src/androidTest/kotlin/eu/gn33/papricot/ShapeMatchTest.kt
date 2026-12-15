// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.feature.viewer.canvas.DrawnShape
import eu.gn33.papricot.feature.viewer.canvas.ShapeKind
import eu.gn33.papricot.feature.viewer.canvas.ShapeStyle
import eu.gn33.papricot.feature.viewer.canvas.drawLook
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * A shape as it is drawn while drawing and the annotation written from it, drawn by the engine from a saved file, look the
 * same at zoom 1, give or take a pixel (docs/adr/0041-shapes.md): borders, fills, see-through ones, line endings and clouds.
 */
@RunWith(AndroidJUnit4::class)
class ShapeMatchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)
    private val saved = File(instrumentation.targetContext.cacheDir, "shape-match.pdf")

    @After
    fun cleanUp() {
        engine.close()
        saved.delete()
    }

    @Test
    fun aFilledSeeThroughRectangleMatches() = runTest {
        checkMatch(shape(ShapeKind.Rectangle, ShapeStyle(RED, 4f, 0.5f, fill = YELLOW), Point(100f, 420f), Point(300f, 560f)))
    }

    @Test
    fun anEllipseMatches() = runTest {
        checkMatch(shape(ShapeKind.Ellipse, ShapeStyle(BLUE, 2f, 1f), Point(520f, 600f), Point(320f, 430f)))
    }

    @Test
    fun anArrowWithAClosedStartMatches() = runTest {
        val style = ShapeStyle(BLUE, 3f, 1f, lineStart = LineEnding.ClosedArrow, lineEnd = LineEnding.OpenArrow)
        checkMatch(shape(ShapeKind.Arrow, style, Point(110f, 760f), Point(400f, 620f)))
    }

    @Test
    fun connectedLinesWithEveryOtherEndingMatch() = runTest {
        val points = listOf(Point(100f, 700f), Point(200f, 450f), Point(300f, 700f), Point(400f, 450f), Point(500f, 700f))
        for ((start, end) in listOf(
            LineEnding.Circle to LineEnding.Slash,
            LineEnding.Square to LineEnding.Diamond,
            LineEnding.Butt to LineEnding.ReversedOpenArrow
        )) {
            checkMatch(DrawnShape(0, ShapeKind.Polyline, points, ShapeStyle(RED, 2f, 1f, lineStart = start, lineEnd = end)))
        }
    }

    @Test
    fun aFilledPolygonMatches() = runTest {
        val points = listOf(Point(120f, 760f), Point(480f, 740f), Point(300f, 420f), Point(260f, 600f))
        // Two points wide: drawn here at a pixel a point, a line a pixel wide is drawn without its sharp corners' tips, as
        // Android draws such thin lines; on a screen, a point is two pixels or more.
        checkMatch(DrawnShape(0, ShapeKind.Polygon, points, ShapeStyle(BLUE, 2f, 1f, fill = YELLOW)))
    }

    @Test
    fun cloudsMatch() = runTest {
        // Drawn one way round and the other: the arcs bulge out of the shape either way.
        val points = listOf(Point(120f, 440f), Point(480f, 460f), Point(440f, 760f), Point(140f, 700f))
        checkMatch(DrawnShape(0, ShapeKind.Cloud, points, ShapeStyle(RED, 2f, 0.75f, fill = YELLOW)))
        checkMatch(DrawnShape(0, ShapeKind.Cloud, points.reversed(), ShapeStyle(BLUE, 4f, 1f)))
    }

    private fun shape(kind: ShapeKind, style: ShapeStyle, from: Point, to: Point) = DrawnShape(0, kind, listOf(from, to), style)

    private suspend fun checkMatch(shape: DrawnShape) {
        val content = checkNotNull(shape.content(author = ""))
        val (paper, shown) = engine.openOrFail(smoke()).use { session ->
            val paper = drawnByEngine(session)
            paper to drawnOver(paper, content)
        }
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
        val where = "${shape.kind} ${shape.style}"
        assertWithMessage("$where draws something").that(shown.differsFrom(paper)).isGreaterThan(MIN_DRAWN)
        assertWithMessage("$where: pixels on screen unlike any near them in the file").that(unmatched(shown, written)).isEmpty()
        assertWithMessage("$where: pixels in the file unlike any near them on screen").that(unmatched(written, shown)).isEmpty()
    }

    /** [content] drawn as the canvas draws a shape while drawing at zoom 1, over [paper]. */
    private fun drawnOver(paper: Pixels, content: AnnotationContent): Pixels {
        val image = ImageBitmap(paper.width, paper.height)
        val bitmap = image.asAndroidBitmap()
        bitmap.setPixels(paper.colors, 0, paper.width, 0, 0, paper.width, paper.height)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(paper.width.toFloat(), paper.height.toFloat())) {
            drawLook(content, Offset.Zero, scale = 1f)
        }
        return Pixels(paper.width, paper.height) { x, y -> bitmap.getPixel(x, y) }
    }

    private suspend fun drawnByEngine(session: DocumentSession): Pixels =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), 1f)).use { page ->
            Pixels(page.width, page.height) { x, y -> page.argbAt(x, y) }
        }

    /**
     * The pixels of [from] that no pixel of [to] within one pixel looks like, nor a blend of two of them: an edge that falls
     * between two pixels may be drawn a little on either, or mixed into both.
     */
    private fun unmatched(from: Pixels, to: Pixels): List<String> = buildList {
        // The first ones, which say enough.
        for (y in 0 until from.height) {
            for (x in 0 until from.width) {
                val color = from.at(x, y) ?: continue
                val around = (-1..1).flatMap { dy -> (-1..1).mapNotNull { dx -> to.at(x + dx, y + dy) } }
                if (around.none { close(color, it) } && around.none { a -> around.any { b -> blends(color, a, b) } }) {
                    add("($x, $y) ${hex(color)}, near it ${around.joinToString(transform = ::hex)}")
                }
            }
        }
    }.take(MAX_REPORTED)

    private fun hex(color: Int) = "#%06X".format(color and RGB)

    private fun close(a: Int, b: Int): Boolean = CHANNELS.all { shift -> abs(a.channel(shift) - b.channel(shift)) <= COLOR_TOLERANCE }

    /** Whether [color] is close to [a] and [b] mixed in some measure. */
    private fun blends(color: Int, a: Int, b: Int): Boolean {
        val along = CHANNELS.sumOf { (color.channel(it) - b.channel(it)) * (a.channel(it) - b.channel(it)) }.toFloat()
        val length = CHANNELS.sumOf { (a.channel(it) - b.channel(it)).let { d -> d * d } }
        val t = if (length == 0) 0f else (along / length).coerceIn(0f, 1f)
        return CHANNELS.all { shift ->
            abs(color.channel(shift) - (t * a.channel(shift) + (1 - t) * b.channel(shift))) <= COLOR_TOLERANCE
        }
    }

    private fun Int.channel(shift: Int) = this ushr shift and BYTE

    private fun smoke() = ByteArraySource("smoke.pdf", instrumentation.context.assets.open(SmokeDocument.ASSET).use { it.readBytes() })

    /** Opaque pixels of an image [width] by [height]. */
    private class Pixels(val width: Int, val height: Int, at: (x: Int, y: Int) -> Int) {
        val colors = IntArray(width * height) { at(it % width, it / width) }

        fun at(x: Int, y: Int): Int? = if (x in 0 until width && y in 0 until height) colors[y * width + x] else null

        /** How many pixels differ from [other]'s. */
        fun differsFrom(other: Pixels): Int = colors.indices.count { colors[it] != other.colors[it] }
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val RED = 0xD32F2F
        const val BLUE = 0x1565C0
        const val YELLOW = 0xFFEB3B
        const val BYTE = 0xFF
        const val RGB = 0xFFFFFF
        val CHANNELS = 0..16 step 8

        /** How far a pixel's channels may differ and it still looks alike: edges are smoothed a little differently. */
        const val COLOR_TOLERANCE = 64

        /** Fewer changed pixels than the thinnest shape here covers. */
        const val MIN_DRAWN = 500
        const val MAX_REPORTED = 20
    }
}
