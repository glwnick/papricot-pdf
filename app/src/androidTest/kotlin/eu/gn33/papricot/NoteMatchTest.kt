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
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.feature.viewer.canvas.NoteStyle
import eu.gn33.papricot.feature.viewer.canvas.drawNoteAt
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A note as the app draws it while its text is written and the annotation written from it, drawn by the engine from a
 * saved file, look the same, give or take a pixel (docs/adr/0043-notes.md): every icon, on light and dark colors, see-
 * through, and in bounds smaller than MuPDF draws a note in. Drawn four pixels a point, as a note is small.
 */
@RunWith(AndroidJUnit4::class)
class NoteMatchTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)
    private val saved = File(instrumentation.targetContext.cacheDir, "note-match.pdf")

    @After
    fun cleanUp() {
        engine.close()
        val _ = saved.delete()
    }

    @Test
    fun everyIconMatches() = runTest {
        for (icon in NoteIcon.entries) checkMatch(NoteStyle(icon, YELLOW, 1f), NOTE)
    }

    @Test
    fun aWhiteIconOnADarkColorMatches() = runTest {
        checkMatch(NoteStyle(NoteIcon.Help, DARK_BLUE, 1f), NOTE)
    }

    @Test
    fun aSeeThroughNoteMatches() = runTest {
        checkMatch(NoteStyle(NoteIcon.Key, RED, 0.5f), NOTE)
    }

    @Test
    fun aSmallerNoteIsDrawnAsLargeAsAnyAndMatches() = runTest {
        checkMatch(NoteStyle(NoteIcon.Paragraph, YELLOW, 1f), Rect(300f, 500f, 306f, 506f))
    }

    private suspend fun checkMatch(style: NoteStyle, bounds: Rect) {
        val content = AnnotationContent(
            kind = AnnotationKind.Text,
            bounds = bounds,
            color = style.color,
            opacity = style.opacity,
            text = "A note",
            icon = style.icon,
        )
        val (paper, shown) = engine.openOrFail(smoke()).use { session ->
            val paper = drawnByEngine(session)
            paper to drawnOver(paper, style, bounds)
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
        val where = "$style over $bounds"
        assertWithMessage("$where draws something").that(shown.differsFrom(paper)).isGreaterThan(MIN_DRAWN)
        assertWithMessage("$where: pixels on screen unlike any near them in the file").that(unmatched(shown, written)).isEmpty()
        assertWithMessage("$where: pixels in the file unlike any near them on screen").that(unmatched(written, shown)).isEmpty()
    }

    /** A note in [style] over [bounds] drawn as the canvas draws one being written, over [paper]. */
    private fun drawnOver(paper: Pixels, style: NoteStyle, bounds: Rect): Pixels {
        val image = ImageBitmap(paper.width, paper.height)
        val bitmap = image.asAndroidBitmap()
        bitmap.setPixels(paper.colors, 0, paper.width, 0, 0, paper.width, paper.height)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(paper.width.toFloat(), paper.height.toFloat())) {
            // The area's top left is the image's.
            drawNoteAt(style, bounds, Offset(-AREA.left.toFloat(), -AREA.top.toFloat()), SCALE)
        }
        return Pixels(paper.width, paper.height) { x, y -> bitmap.getPixel(x, y) }
    }

    /** The part of the page around the notes, as the engine draws it. */
    private suspend fun drawnByEngine(session: DocumentSession): Pixels =
        session.render(RenderRequest(PAGE, SCALE, AREA)).use { page -> Pixels(page.width, page.height) { x, y -> page.argbAt(x, y) } }

    private fun smoke() = ByteArraySource("smoke.pdf", instrumentation.context.assets.open(SmokeDocument.ASSET).use { it.readBytes() })

    private companion object {
        val PAGE = PageIndex(0)
        val NOTE = Rect(300f, 500f, 320f, 520f)
        const val SCALE = 4f

        /** The pixels around the notes, with room for a pixel more on each side. */
        val AREA = PixelRegion(left = 1180, top = 1980, width = 120, height = 120)
        const val YELLOW = 0xFFEB3B
        const val RED = 0xD32F2F
        const val DARK_BLUE = 0x1A237E

        /** Fewer changed pixels than the frame of the smallest note covers, four pixels a point. */
        const val MIN_DRAWN = 300
    }
}
