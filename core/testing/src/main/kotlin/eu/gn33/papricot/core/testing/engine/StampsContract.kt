// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.math.abs

/**
 * How every [DocumentEngine] makes stamps (docs/adr/0046-outline-stamps-flattening.md), on `smoke.pdf`
 * ([SmokeDocument]). Subclass it once per engine, like [DocumentEditingContract].
 */
abstract class StampsContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val sources = mutableListOf<DocumentSource>()

    private fun smoke(): DocumentSource = smokeSource().also(sources::add)

    @After
    fun closeSourcesAndVerify() {
        sources.forEach { it.close() }
        verifyAfterTest()
    }

    @Test
    fun wordsMakeAStampAsLargeAsFitsCenteredAsOneStep() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val result = session.edit(DocumentEdit.AddStamp(PAGE, BOX, APPROVED, AUTHOR))

            val stamp = onlyStamp(session)
            assertThat(result.added).isEqualTo(stamp.id)
            assertThat(stamp.content.color).isEqualTo(APPROVED.color)
            assertThat(stamp.content.text).isEqualTo("${APPROVED.title}\n${APPROVED.detail}")
            assertThat(stamp.content.author).isEqualTo(AUTHOR)
            assertFitsCentered(stamp.content.bounds, BOX)
            assertWithMessage("${result.changes} cover the stamp")
                .that(result.changes.single().areas.any { it.coversNear(stamp.content.bounds, POINT_TOLERANCE) }).isTrue()
            assertThat(result.state.canUndo).isTrue()

            session.undo()
            assertThat(session.annotations(PAGE)).isEmpty()
            session.redo()
            assertThat(onlyStamp(session).content.bounds).isEqualTo(stamp.content.bounds)
        }
    }

    @Test
    fun wordsInAnyScriptAndWithoutASecondLineMakeAStamp() = runTest {
        engine.openOrFail(smoke()).use { session ->
            for (title in listOf("מאושר", "承認済み", "معتمد", "ОДОБРЕНО")) {
                session.edit(DocumentEdit.AddStamp(PAGE, BOX, Stamp.Words("SBApproved", title, "", COLOR)))
            }
            val stamps = session.annotations(PAGE)
            assertThat(stamps.map { it.content.text }).containsExactly("מאושר", "承認済み", "معتمد", "ОДОБРЕНО").inOrder()
            for (stamp in stamps) assertFitsCentered(stamp.content.bounds, BOX)
        }
    }

    @Test
    fun aPictureMakesAStampOfItsProportions() = runTest {
        engine.openOrFail(smoke()).use { session ->
            // As the box: twice as wide as high.
            val picture = Stamp.Picture(TestPictures.png(PICTURE_WIDTH, PICTURE_HEIGHT, COLOR))
            session.edit(DocumentEdit.AddStamp(PAGE, BOX, picture))

            val stamp = onlyStamp(session)
            assertThat(stamp.content.color).isNull()
            assertThat(stamp.content.text).isEmpty()
            assertThat(stamp.content.bounds.coversNear(BOX, POINT_TOLERANCE)).isTrue()
            assertThat(BOX.coversNear(stamp.content.bounds, POINT_TOLERANCE)).isTrue()
        }
    }

    @Test
    fun aSignatureMakesAStampThatFitsWithOrWithoutItsDate() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val image = TestPictures.png(PICTURE_WIDTH, PICTURE_HEIGHT, COLOR)
            // A wide box and a high one: the date goes beside the signature in one, below it in the other.
            for (box in listOf(BOX, Rect(100f, 100f, 400f, 120f), Rect(100f, 100f, 150f, 300f))) {
                for (date in listOf("25 Dec 2026", "25 בדצמ׳ 2026", "")) {
                    val result = session.edit(DocumentEdit.AddStamp(PAGE, box, Stamp.Signature(image, "Signature", date), AUTHOR))

                    val stamp = onlyStamp(session)
                    assertThat(result.added).isEqualTo(stamp.id)
                    assertThat(stamp.content.text).isEqualTo(if (date.isEmpty()) "Signature" else "Signature\n$date")
                    assertThat(stamp.content.author).isEqualTo(AUTHOR)
                    assertFitsCentered(stamp.content.bounds, box)
                    session.undo()
                    assertThat(session.annotations(PAGE)).isEmpty()
                }
            }
        }
    }

    @Test
    fun aSignatureIsFlattenedAsOneMoreStep() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val signature = Stamp.Signature(TestPictures.png(PICTURE_WIDTH, PICTURE_HEIGHT, COLOR), "Initials", "25 Dec 2026")
            val id = checkNotNull(session.edit(DocumentEdit.AddStamp(PAGE, BOX, signature)).added)

            session.edit(DocumentEdit.FlattenAnnotations(PAGE, listOf(id)))
            assertThat(session.annotations(PAGE)).isEmpty()

            session.undo()
            assertThat(onlyStamp(session).id).isEqualTo(id)
        }
    }

    @Test
    fun bytesThatAreNoPictureFailAndChangeNothing() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val bytes = "Not a picture at all".encodeToByteArray()
            for (stamp in listOf(Stamp.Picture(bytes), Stamp.Signature(bytes, "Signature"))) {
                assertThrowsSuspending<IllegalArgumentException> { session.edit(DocumentEdit.AddStamp(PAGE, BOX, stamp)) }
            }
            assertThat(session.annotations(PAGE)).isEmpty()
            assertThat(session.editState().canUndo).isFalse()
        }
    }

    @Test
    fun aStampMovesAndResizesKeepingWhatItIs() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val id = checkNotNull(session.edit(DocumentEdit.AddStamp(PAGE, BOX, APPROVED)).added)
            val from = onlyStamp(session).content.bounds
            val to = Rect(from.left + SHIFT, from.top + SHIFT, from.right + 2 * SHIFT, from.bottom + 2 * SHIFT)

            session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(id), eu.gn33.papricot.core.model.Placement(from, to)))

            val moved = onlyStamp(session)
            assertThat(
                moved.content.bounds.coversNear(to, POINT_TOLERANCE) && to.coversNear(moved.content.bounds, POINT_TOLERANCE)
            ).isTrue()
            assertThat(moved.content.color).isEqualTo(APPROVED.color)
            assertThat(moved.content.text).isEqualTo("${APPROVED.title}\n${APPROVED.detail}")
        }
    }

    private suspend fun onlyStamp(session: DocumentSession): Annotation {
        val annotations = session.annotations(PAGE)
        assertThat(annotations.map { it.content.kind }).containsExactly(AnnotationKind.Stamp)
        return annotations.single()
    }

    /** [bounds] inside [box], centered in it, and as wide or as high as it. */
    private fun assertFitsCentered(bounds: Rect, box: Rect) {
        assertWithMessage("$bounds in $box").that(box.coversNear(bounds, POINT_TOLERANCE)).isTrue()
        assertThat((bounds.left + bounds.right) / 2).isWithin(POINT_TOLERANCE).of((box.left + box.right) / 2)
        assertThat((bounds.top + bounds.bottom) / 2).isWithin(POINT_TOLERANCE).of((box.top + box.bottom) / 2)
        val spans = abs(bounds.width - box.width) <= POINT_TOLERANCE || abs(bounds.height - box.height) <= POINT_TOLERANCE
        assertWithMessage("$bounds spans $box across or down").that(spans).isTrue()
    }

    private companion object {
        val PAGE = PageIndex(0)
        val BOX = Rect(100f, 100f, 300f, 200f)
        const val COLOR = 0x2E7D32
        val APPROVED = Stamp.Words("SBApproved", "APPROVED", "17 Dec 2026", COLOR)
        const val AUTHOR = "Dana Levi"
        const val PICTURE_WIDTH = 40
        const val PICTURE_HEIGHT = 20
        const val SHIFT = 20f
        const val POINT_TOLERANCE = 0.05f
    }
}
