// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.math.abs

/**
 * How every [DocumentEngine] flattens annotations and adds outline entries (docs/adr/0046-outline-stamps-flattening.md), and
 * changes what a document says of itself (docs/adr/0073-tools-and-document-details.md),
 * checked against `annotations.pdf` ([AnnotationsDocument]) and `smoke.pdf` ([SmokeDocument]).
 *
 * Subclass it once per engine, like [DocumentEditingContract]: the fake on the JVM, MuPDF in process and across
 * processes in instrumented tests.
 */
@Suppress("TooManyFunctions")
abstract class DocumentWideEditsContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** A new source with the content of `annotations.pdf`. */
    protected abstract fun annotationsSource(): DocumentSource

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val sources = mutableListOf<DocumentSource>()

    private fun smoke(): DocumentSource = smokeSource().also(sources::add)

    private fun annotated(): DocumentSource = annotationsSource().also(sources::add)

    @After
    fun closeSourcesAndVerify() {
        sources.forEach { it.close() }
        verifyAfterTest()
    }

    @Test
    fun detailsAreChangedAsOneStep() = runTest {
        for (source in listOf(smoke(), annotated())) {
            engine.openOrFail(source).use { session ->
                val before = session.metadata()
                val result = session.edit(DETAILS)

                assertThat(result.detailsChanged).isTrue()
                assertThat(result.changedAnything).isTrue()
                assertThat(result.changes).isEmpty()
                assertThat(result.outlineChanged).isFalse()
                assertThat(result.state.hasUnsavedChanges).isTrue()
                val changed = before.copy(title = DETAILS.title, author = DETAILS.author, subject = null, keywords = DETAILS.keywords)
                assertThat(session.metadata()).isEqualTo(changed)

                assertThat(session.edit(DETAILS).changedAnything).isFalse()

                val undone = session.undo()
                assertThat(undone.detailsChanged).isTrue()
                assertThat(undone.state.canUndo).isFalse()
                assertThat(session.metadata()).isEqualTo(before)

                assertThat(session.redo().detailsChanged).isTrue()
                assertThat(session.metadata()).isEqualTo(changed)

                session.undo()
                session.edit(DETAILS.copy(title = "Another"))
                assertThat(session.metadata()).isEqualTo(changed.copy(title = "Another"))
            }
        }
    }

    @Test
    fun flattenedAnnotationsLookAsBeforeAndAreAnnotationsNoMoreAsOneStep() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val before = pixelsOf(session, PAGE)
            val flattened = listOf(AnnotationsDocument.SQUARE, AnnotationsDocument.NOTE, AnnotationsDocument.INK)
            // The area of an annotation drawn through points is the engine's to work out.
            val read = session.annotations(PAGE).associateBy { it.id }

            val result = session.edit(DocumentEdit.FlattenAnnotations(PAGE, flattened.map { it.id }))

            for (annotation in flattened) assertRedraws(result, read.getValue(annotation.id).content.bounds)
            assertThat(result.outlineChanged).isFalse()
            assertThat(result.state.canUndo).isTrue()
            assertThat(result.state.hasUnsavedChanges).isTrue()
            // The note's thread goes with it.
            val gone = flattened + AnnotationsDocument.REPLY + AnnotationsDocument.STATUS
            assertThat(session.annotations(PAGE).map { it.id })
                .containsExactlyElementsIn(AnnotationsDocument.PAGE_ONE.map { it.id } - gone.map { it.id }.toSet()).inOrder()
            assertSameLook(pixelsOf(session, PAGE), before, "flattened")

            session.undo()
            assertThat(session.annotations(PAGE).map { it.id }).containsExactlyElementsIn(AnnotationsDocument.PAGE_ONE.map { it.id })
            assertSameLook(pixelsOf(session, PAGE), before, "undone")

            session.redo()
            assertThat(session.annotations(PAGE).map { it.id }).containsNoneIn(gone.map { it.id })
        }
    }

    @Test
    fun flatteningEveryAnnotationFlattensEveryPageAsOneStep() = runTest {
        engine.openOrFail(annotated()).use { session ->
            val second = PageIndex(1)
            val before = pixelsOf(session, PAGE) to pixelsOf(session, second)

            val result = session.edit(DocumentEdit.FlattenAllAnnotations)

            assertThat(result.changes.map { it.page }).containsExactly(PAGE, second)
            assertThat(session.annotations(PAGE)).isEmpty()
            assertThat(session.annotations(second)).isEmpty()
            assertSameLook(pixelsOf(session, PAGE), before.first, "page 1")
            assertSameLook(pixelsOf(session, second), before.second, "page 2")
            // Form fields are not annotations a reader makes: the signature field stays.
            assertThat(session.info.signatureCount).isEqualTo(AnnotationsDocument.SIGNATURE_FIELDS)

            val undone = session.undo()
            assertThat(undone.changes.map { it.page }).containsExactly(PAGE, second)
            assertThat(session.annotations(PAGE)).hasSize(AnnotationsDocument.PAGE_ONE.size)
            assertThat(session.annotations(second)).hasSize(AnnotationsDocument.PAGE_TWO.size)
            assertThat(session.editState().canUndo).isFalse()
        }
    }

    @Test
    fun flatteningADocumentWithoutAnnotationsIsNoStep() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val result = session.edit(DocumentEdit.FlattenAllAnnotations)
            assertThat(result.changedAnything).isFalse()
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    @Test
    fun flatteningAnnotationsThatAreNotThereFailsAndChangesNothing() = runTest {
        engine.openOrFail(annotated()).use { session ->
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.FlattenAnnotations(PAGE, listOf(AnnotationsDocument.SQUARE.id, AnnotationId(MISSING_ID))))
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
            assertThat(session.annotations(PAGE)).hasSize(AnnotationsDocument.PAGE_ONE.size)
        }
    }

    @Test
    fun outlineEntriesGoUnderAHeadingAtTheEndAndComeOffOnUndo() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val original = session.outline()
            val entries = listOf(DocumentEdit.OutlineEntry("Start here", PAGE), DocumentEdit.OutlineEntry("Página dos · 二", PageIndex(1)))

            val result = session.edit(DocumentEdit.AddOutlineEntries(HEADING, entries))

            assertThat(result.outlineChanged).isTrue()
            assertThat(result.changes).isEmpty()
            assertThat(result.state.canUndo).isTrue()
            assertThat(result.state.hasUnsavedChanges).isTrue()
            assertThat(session.outline()).isEqualTo(original + heading(entries))

            val undone = session.undo()
            assertThat(undone.outlineChanged).isTrue()
            assertThat(session.outline()).isEqualTo(original)
            val redone = session.redo()
            assertThat(redone.outlineChanged).isTrue()
            assertThat(session.outline()).isEqualTo(original + heading(entries))
        }
    }

    @Test
    fun entriesAlreadyUnderTheHeadingAreNotAddedAgain() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val first = listOf(DocumentEdit.OutlineEntry("One", PAGE))
            session.edit(DocumentEdit.AddOutlineEntries(HEADING, first))

            val again = session.edit(DocumentEdit.AddOutlineEntries(HEADING, first))
            assertThat(again.changedAnything).isFalse()

            // The same title to another page is another entry.
            val more = listOf(DocumentEdit.OutlineEntry("One", PAGE), DocumentEdit.OutlineEntry("One", PageIndex(1)))
            assertThat(session.edit(DocumentEdit.AddOutlineEntries(HEADING, more)).outlineChanged).isTrue()
            val added = session.outline().last()
            assertThat(added.title).isEqualTo(HEADING)
            assertThat(added.children.map { it.title to it.target }).containsExactly(
                "One" to LinkTarget.Page(PAGE, Point(0f, 0f)),
                "One" to LinkTarget.Page(PageIndex(1), Point(0f, 0f)),
            ).inOrder()
            assertThat(session.outline().count { it.title == HEADING }).isEqualTo(1)
        }
    }

    @Test
    fun outlineEntriesOutsideTheDocumentFail() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThrowsSuspending<IllegalArgumentException> {
                session.edit(DocumentEdit.AddOutlineEntries(HEADING, listOf(DocumentEdit.OutlineEntry("Far", PageIndex(OUTSIDE)))))
            }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
    }

    private fun heading(entries: List<DocumentEdit.OutlineEntry>) = OutlineItem(
        HEADING,
        LinkTarget.Page(entries.first().page, Point(0f, 0f)),
        entries.map { OutlineItem(it.title, LinkTarget.Page(it.page, Point(0f, 0f)), emptyList()) },
    )

    private suspend fun pixelsOf(session: DocumentSession, page: PageIndex): Pixels =
        session.render(RenderRequest.wholePage(page, session.pageSize(page), zoom = 1f)).use { Pixels(it.width, it.height, it.bytes()) }

    private class Pixels(val width: Int, val height: Int, val bytes: ByteArray)

    /** Whether [actual] looks like [expected]: no more than a few pixels differ, and those little. */
    private fun assertSameLook(actual: Pixels, expected: Pixels, where: String) {
        assertWithMessage("$where size").that(actual.width to actual.height).isEqualTo(expected.width to expected.height)
        var differing = 0
        for (index in actual.bytes.indices) {
            if (abs((actual.bytes[index].toInt() and BYTE) - (expected.bytes[index].toInt() and BYTE)) > CHANNEL_TOLERANCE) differing++
        }
        assertWithMessage("$where: channels that differ").that(differing).isAtMost(actual.bytes.size / DIFFERING_SHARE)
    }

    private fun assertRedraws(result: EditResult, area: Rect) {
        val covered = result.changes.filter { it.page == PAGE }.flatMap { it.areas }
        assertWithMessage("${result.changes} covers $area").that(covered.any { it.coversNear(area, POINT_TOLERANCE) }).isTrue()
    }

    private companion object {
        /** Longer than what MuPDF's own reading of details takes, in letters of two, three and four bytes; one is taken away. */
        val DETAILS = DocumentEdit.SetDetails(
            title = "דו\"ח שנתי 📚 文書 & <notes> ".repeat(20).trim(),
            author = "Dana Levi; José Núñez",
            subject = " ",
            keywords = "reports, 文書, 🗂",
        )

        val PAGE = PageIndex(0)
        const val HEADING = "Bookmarks"
        const val POINT_TOLERANCE = 0.02f
        const val MISSING_ID = 999_999
        const val OUTSIDE = 1_000
        const val BYTE = 0xFF
        const val CHANNEL_TOLERANCE = 24

        /** At most one channel in this many differs. */
        const val DIFFERING_SHARE = 2_000
    }
}
