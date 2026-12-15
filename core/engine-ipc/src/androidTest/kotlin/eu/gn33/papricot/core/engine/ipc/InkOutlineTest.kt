// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.assertColorNear
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Ink whose width changes along it is drawn as its outline, through the isolated engine, and keeps that look through
 * undo, redo, and a saved file opened again (docs/adr/0040-ink.md).
 */
@RunWith(AndroidJUnit4::class)
class InkOutlineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)
    private val saved = File(instrumentation.targetContext.cacheDir, "ink-outline.pdf")

    @After
    fun cleanUp() {
        engine.close()
        saved.delete()
    }

    @Test
    fun theOutlineIsWhatIsDrawnInItsColorAndOpacity() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val _ = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, STROKE)).added)
            checkDrawn(session, BLUE)
        }
        engine.openOrFail(smoke()).use { session ->
            val _ = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, STROKE.copy(opacity = 0.5f))).added)
            checkDrawn(session, HALF_BLUE)
        }
    }

    @Test
    fun theOutlineStaysThroughUndoRedoAndASavedFile() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val _ = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, STROKE)).added)
            val _ = session.undo()
            assertColorNear(pixelAt(session, WIDE), WHITE, where = "after undo")
            val _ = session.redo()
            checkDrawn(session, BLUE)
            val descriptor = ParcelFileDescriptor.open(
                saved,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            )
            // The session owns the file it saved into, and closes it.
            val _ = session.save(FileDescriptorFile(saved.name, descriptor.fileDescriptor, descriptor))
        }
        engine.openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { session ->
            val ink = session.annotations(PAGE).single().content
            checkDrawn(session, BLUE)
            assertColorNear(ink.color ?: 0, BLUE and RGB, where = "color")
        }
    }

    /** The wide end of the stroke is in [color], far beyond its border, and the paper just outside it is not. */
    private suspend fun checkDrawn(session: DocumentSession, color: Int) {
        assertColorNear(pixelAt(session, WIDE), color, tolerance = TOLERANCE, where = "inside the wide end")
        assertColorNear(pixelAt(session, NARROW), color, tolerance = TOLERANCE, where = "inside the narrow end")
        assertColorNear(pixelAt(session, OUTSIDE), WHITE, where = "outside the outline")
        assertColorNear(pixelAt(session, BESIDE_NARROW), WHITE, where = "beside the narrow end, within its border")
    }

    private suspend fun pixelAt(session: DocumentSession, point: Point): Int =
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), ZOOM)).use {
            it.argbAt((point.x * ZOOM).toInt(), (point.y * ZOOM).toInt())
        }

    private fun smoke() = ByteArraySource("smoke.pdf", instrumentation.context.assets.open(SmokeDocument.ASSET).use { it.readBytes() })

    private companion object {
        val PAGE = PageIndex(0)
        const val ZOOM = 2f
        const val TOLERANCE = 6
        const val RGB = 0xFFFFFF
        const val BLUE = 0xFF1565C0.toInt()
        const val HALF_BLUE = 0xFF8AB2DF.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()

        /** Below the green box, on white paper: a stroke along y 500 that widens from 2 to 40 points. */
        val STROKE = AnnotationContent(
            kind = AnnotationKind.Ink,
            bounds = Rect(100f, 480f, 300f, 520f),
            color = BLUE and RGB,
            borderWidth = 21f,
            ink = listOf(listOf(Point(100f, 500f), Point(300f, 500f))),
            outline = listOf(listOf(Point(100f, 499f), Point(300f, 480f), Point(300f, 520f), Point(100f, 501f))),
        )
        val WIDE = Point(295f, 484f)
        val NARROW = Point(104f, 500f)
        val OUTSIDE = Point(295f, 476f)

        /** Within the stroke's border, so a line through its ink list would cover it, but outside its outline. */
        val BESIDE_NARROW = Point(110f, 506f)
    }
}
