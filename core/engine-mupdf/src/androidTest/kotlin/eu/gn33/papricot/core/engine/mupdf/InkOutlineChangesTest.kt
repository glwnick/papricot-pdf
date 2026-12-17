// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.assertColorNear
import eu.gn33.papricot.core.testing.engine.assetSource
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ink the app drew keeps the shape its pen gave it (docs/adr/0044-selecting-and-erasing.md) when it is moved, resized,
 * recolored or partly erased: MuPDF would draw it again as a line of one width.
 */
@RunWith(AndroidJUnit4::class)
class InkOutlineChangesTest {
    private val context = InstrumentationRegistry.getInstrumentation().context

    @Test
    fun movedResizedRecoloredAndErasedInkKeepsItsOutline() = runTest {
        MuPdfDocumentEngine().openOrFail(context.assetSource(SmokeDocument.ASSET)).use { session ->
            val id = checkNotNull(session.edit(DocumentEdit.AddAnnotation(PAGE, WEDGE)).added)
            // The wide end reaches 9.5 points from the line, beyond the 1-point border MuPDF would draw it with.
            assertColorAt(session, Point(290f, 457f), BLUE)
            assertColorAt(session, Point(110f, 455f), WHITE)

            val _ = session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(id), Placement.by(0f, DOWN)))
            assertColorAt(session, Point(290f, 457f), WHITE)
            assertColorAt(session, Point(290f, 457f + DOWN), BLUE)
            assertColorAt(session, Point(110f, 455f + DOWN), WHITE)

            val _ = session.edit(DocumentEdit.RestyleAnnotations(PAGE, listOf(id), color = RED_RGB))
            assertColorAt(session, Point(290f, 457f + DOWN), RED)

            // Twice as high: the wide end reaches 19 points from the line.
            val box = session.annotations(PAGE).single().content.bounds
            val taller = Rect(box.left, box.top - box.height / 2, box.right, box.bottom + box.height / 2)
            val _ = session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(id), Placement(box, taller)))
            assertColorAt(session, Point(290f, 465f + DOWN), RED)

            val _ = session.edit(DocumentEdit.EraseInk(PAGE, listOf(Point(250f, 430f + DOWN), Point(250f, 470f + DOWN)), radius = 5f))
            assertColorAt(session, Point(250f, 450f + DOWN), WHITE)
            assertColorAt(session, Point(290f, 465f + DOWN), RED)
            assertColorAt(session, Point(200f, 450f + DOWN), RED)
            assertThat(session.annotations(PAGE).single().content.ink).hasSize(2)
        }
    }

    private suspend fun assertColorAt(session: DocumentSession, point: Point, expected: Int) {
        session.render(RenderRequest.wholePage(PAGE, session.pageSize(PAGE), zoom = 1f)).use { pixels ->
            assertColorNear(pixels.argbAt(point.x.toInt(), point.y.toInt()), expected, tolerance = TOLERANCE, where = "$point")
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val DOWN = 150f
        const val WHITE = -0x1
        const val BLUE = 0xFF0000FF.toInt()
        const val RED = 0xFFFF0000.toInt()
        const val RED_RGB = 0xFF0000
        const val TOLERANCE = 4

        /**
         * A level stroke from 100 to 300 points, on paper with nothing else on it, that widens from 1 to 20 points, as a
         * pen pressed ever harder draws it.
         */
        val WEDGE = AnnotationContent(
            kind = AnnotationKind.Ink,
            bounds = Rect(100f, 440f, 300f, 460f),
            color = 0x0000FF,
            borderWidth = 1f,
            ink = listOf(listOf(Point(100f, 450f), Point(300f, 450f))),
            outline = listOf(listOf(Point(100f, 449.5f), Point(300f, 440f), Point(300f, 460f), Point(100f, 450.5f))),
        )
    }
}
