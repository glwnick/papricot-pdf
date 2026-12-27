// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PendingRedactions
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * How every [DocumentEngine] takes out what lies under marks (docs/adr/0080-redaction.md), checked against `redact.pdf`
 * ([RedactDocument]). Subclass it once per engine, like [DocumentSavingContract].
 */
@Suppress("TooManyFunctions")
abstract class RedactionContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    protected abstract fun redactSource(): DocumentSource

    protected abstract fun smokeSource(): DocumentSource

    /** A private directory for the files written; emptied after each test. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    private val engine: DocumentEngine by lazy { createEngine() }
    private val closeables = mutableListOf<AutoCloseable>()
    private val files = mutableListOf<File>()

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        files.forEach { it.delete() }
        verifyAfterTest()
    }

    private suspend fun marked(): DocumentSession = kept(engine.openOrFail(kept(redactSource())))

    private suspend fun smoke(): DocumentSession = kept(engine.openOrFail(kept(smokeSource())))

    /** Saves [session], in full, and opens what it wrote anew. */
    private suspend fun savedAndOpened(session: DocumentSession): DocumentSession {
        val path = File.createTempFile("redact-", ".pdf", scratchDirectory()).also(files::add)
        val access = RandomAccessFile(path, "rw")
        assertThat(session.save(FileDescriptorFile(path.name, access.fd, access)).incremental).isFalse()
        val copy = RandomAccessFile(path, "r")
        return kept(engine.openOrFail(kept(FileDescriptorSource(path.name, copy.fd, copy))))
    }

    @Test
    fun marksAreCountedWithTheTitlesThatRepeatThem() = runTest {
        assertThat(marked().pendingRedactions(withTitles = true)).isEqualTo(RedactDocument.PENDING)
        assertThat(marked().pendingRedactions(withTitles = false)).isEqualTo(RedactDocument.PENDING.copy(titles = 0))
        assertThat(smoke().pendingRedactions(withTitles = true)).isEqualTo(PendingRedactions.None)
    }

    @Test
    fun whatIsMarkedGoesAndTheRestStays() = runTest {
        val session = marked()
        val result = session.edit(DocumentEdit.ApplyRedactions())
        assertThat(result.hiddenDataRemoved).isTrue()
        assertThat(result.changes.map { it.page }).containsExactlyElementsIn(session.info.pages())
        assertThat(result.state).isEqualTo(EditState(canUndo = true, hasUnsavedChanges = true, savesInFull = true))
        assertThat(session.pendingRedactions(withTitles = true)).isEqualTo(PendingRedactions.None)
        assertHoldsNothingMarked(session)

        val saved = savedAndOpened(session)
        assertHoldsNothingMarked(saved)
        assertThat(saved.hiddenData()).doesNotContainKey(HiddenData.EarlierVersions)
        assertThat(saved.info.repaired).isFalse()
    }

    private suspend fun assertHoldsNothingMarked(session: DocumentSession, except: PageIndex? = null) {
        for (page in session.info.pages() - setOfNotNull(except)) {
            // Letters set apart read as words of their own.
            val text = session.textLayout(page).text.replace(SPACE, "")
            for (word in RedactDocument.WORDS[page.value]) assertWithMessage("$page").that(text).contains(word)
            assertWithMessage("$page").that(session.text(page)).doesNotContain(RedactDocument.MARK)
            assertWithMessage("$page").that(session.links(page)).isEmpty()
        }
        assertThat(session.text(TWO)).doesNotContain(RedactDocument.SHARED)
        assertThat(session.annotations(THREE).map { it.id }).containsExactly(RedactDocument.INK)
        assertThat(session.formWidgets(THREE)).isEmpty()
        if (except != FOUR) assertThat(session.formWidgets(FOUR).single().value).isEmpty()
    }

    @Test
    fun titlesLoseItOnlyWhenAsked() = runTest {
        val session = marked()
        val asked = session.edit(DocumentEdit.ApplyRedactions())
        assertThat(asked.outlineChanged).isFalse()
        assertThat(asked.detailsChanged).isFalse()
        assertThat(session.outline().first().title).isEqualTo("About Secret-text")
        session.undo()

        val result = session.edit(DocumentEdit.ApplyRedactions(titles = true))
        assertThat(result.outlineChanged).isTrue()
        assertThat(result.detailsChanged).isTrue()
        val saved = savedAndOpened(session)
        assertThat(saved.outline().map { it.title }).containsExactly("About …", "Kept-title").inOrder()
        assertThat(saved.metadata().title).isEqualTo("Report on …")
    }

    @Test
    fun hiddenDataGoesInTheSameStep() = runTest {
        val session = marked()
        val result = session.edit(DocumentEdit.ApplyRedactions(hidden = setOf(HiddenData.Details, HiddenData.Comments)))
        assertThat(result.detailsChanged).isTrue()
        assertThat(session.metadata().title).isNull()
        assertThat(session.annotations(THREE)).isEmpty()
        assertThat(session.undo().state.canUndo).isFalse()
        assertThat(session.metadata().title).isEqualTo("Report on Secret-text")
    }

    @Test
    fun applyingIsOneStepToUndoAndRedo() = runTest {
        val session = marked()
        val before = session.contents()
        session.edit(DocumentEdit.ApplyRedactions(titles = true))
        val after = session.contents()

        val undone = session.undo()
        assertThat(undone.state.canUndo).isFalse()
        assertThat(undone.state.savesInFull).isFalse()
        assertThat(undone.hiddenDataRemoved).isTrue()
        assertThat(session.pendingRedactions(withTitles = true)).isEqualTo(RedactDocument.PENDING)
        assertThat(session.contents()).isEqualTo(before)

        assertThat(session.redo().hiddenDataRemoved).isTrue()
        assertThat(session.contents()).isEqualTo(after)
    }

    /** All that is on every page, and what leads there. */
    private suspend fun DocumentSession.contents(): List<Any?> = info.pages().flatMap { page ->
        listOf(text(page), annotations(page), links(page), formWidgets(page), pixels(this, page))
    } + outline() + metadata()

    @Test
    fun textAddedToThePageGoesToo() = runTest {
        val session = smoke()
        val content = AnnotationContent(
            AnnotationKind.PageText,
            Rect(50f, 300f, 400f, 320f),
            color = 0,
            text = "Added words",
            fontSize = 12f,
            textStyle = PageTextStyle(),
        )
        session.edit(DocumentEdit.AddAnnotation(ONE, content))
        val place = session.annotations(ONE).single { it.content.kind == AnnotationKind.PageText }.content.bounds
        val text = session.text(ONE)
        mark(session, place)
        assertThat(session.edit(DocumentEdit.ApplyRedactions()).changedAnything).isTrue()
        assertThat(session.annotations(ONE).map { it.content.kind }).containsNoneOf(AnnotationKind.PageText, AnnotationKind.Redact)
        val saved = savedAndOpened(session)
        assertThat(saved.text(ONE)).doesNotContain("Added")
        assertThat(saved.text(ONE).trim()).isEqualTo(text.replace("Added words", "").trim())
        session.pendingRedactions(withTitles = true).let { assertThat(it).isEqualTo(PendingRedactions.None) }
    }

    @Test
    fun aMarkLeavesABlackArea() = runTest {
        val session = smoke()
        val area = Rect(200f, 500f, 260f, 540f)
        mark(session, area)
        assertThat(session.pendingRedactions(withTitles = true)).isEqualTo(PendingRedactions(marks = 1, pages = 1, titles = 0))
        session.edit(DocumentEdit.ApplyRedactions())
        val size = session.pageSize(ONE)
        val width = size.width.toInt()
        val pixels = pixels(session, ONE)
        fun levelAt(x: Int, y: Int) = pixels[(y * width + x) * BYTES_PER_PIXEL].toInt() and 0xFF
        assertThat(levelAt(230, 520)).isEqualTo(0)
        assertThat(levelAt(202, 502)).isEqualTo(0)
        assertThat(levelAt(195, 520)).isNotEqualTo(0)
    }

    @Test
    fun withoutMarksThereIsNoStep() = runTest {
        val session = smoke()
        val result = session.edit(DocumentEdit.ApplyRedactions(titles = true, hidden = HiddenData.entries.toSet()))
        assertThat(result.changedAnything).isFalse()
        assertThat(result.state).isEqualTo(EditState.Unchanged)
    }

    @Test
    fun manyAreasAreMarkedAsOneStep() = runTest {
        val session = marked()
        val before = session.info.pages().map { page -> session.annotations(page).size }
        val passage = listOf(quadOf(Rect(500f, 810f, 590f, 820f)), quadOf(Rect(500f, 822f, 540f, 832f)))
        val areas = listOf(
            DocumentEdit.RedactionArea(FOUR),
            DocumentEdit.RedactionArea(ONE, passage),
            DocumentEdit.RedactionArea(ONE, passage.take(1)),
        )
        val result = session.edit(DocumentEdit.MarkForRedaction(areas))
        assertThat(result.changes.map { it.page }).containsExactly(FOUR, ONE)
        assertThat(session.pendingRedactions(withTitles = true).marks).isEqualTo(RedactDocument.PENDING.marks + areas.size)
        assertThat(session.info.pages().map { session.annotations(it).size - before[it.value] }).containsExactly(2, 0, 0, 1).inOrder()
        assertThat(session.annotations(ONE).takeLast(2).map { it.content.quads }).containsExactly(passage, passage.take(1)).inOrder()

        val undone = session.undo()
        assertThat(undone.state.canUndo).isFalse()
        assertThat(session.pendingRedactions(withTitles = true)).isEqualTo(RedactDocument.PENDING)

        session.redo()
        session.edit(DocumentEdit.ApplyRedactions())
        val saved = savedAndOpened(session)
        assertHoldsNothingMarked(saved, except = FOUR)
        assertThat(saved.text(FOUR)).isEmpty()
        assertThat(saved.textLayout(FOUR).text).isEmpty()
    }

    @Test
    fun aPageThatIsNotThereIsNotMarked() = runTest {
        val session = smoke()
        val areas = listOf(DocumentEdit.RedactionArea(ONE), DocumentEdit.RedactionArea(PageIndex(session.pageCount)))
        assertThrowsSuspending<IllegalArgumentException> { session.edit(DocumentEdit.MarkForRedaction(areas)) }
        assertThat(session.pendingRedactions(withTitles = true)).isEqualTo(PendingRedactions.None)
    }

    /** They wait to be applied: taken for comments, they would go and leave what they mark. */
    @Test
    fun marksAreNoComments() = runTest {
        val session = smoke()
        val before = session.hiddenData()[HiddenData.Comments]
        session.edit(DocumentEdit.MarkForRedaction(listOf(DocumentEdit.RedactionArea(ONE))))
        assertThat(session.hiddenData()[HiddenData.Comments]).isEqualTo(before)
        session.edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet()))
        assertThat(session.pendingRedactions(withTitles = true).marks).isEqualTo(1)
    }

    /** Drawn into the page, a mark would still be seen, but would hide nothing and could not be applied any more. */
    @Test
    fun flatteningLeavesTheMarks() = runTest {
        val session = marked()
        assertThat(session.edit(DocumentEdit.FlattenAllAnnotations).changedAnything).isTrue()
        assertThat(session.pendingRedactions(withTitles = true).marks).isEqualTo(RedactDocument.PENDING.marks)
        assertThat(session.annotations(THREE).map { it.content.kind }.toSet()).containsExactly(AnnotationKind.Redact)

        val ids = session.annotations(THREE).map { it.id }
        assertThat(session.edit(DocumentEdit.FlattenAnnotations(THREE, ids)).changedAnything).isFalse()
        session.edit(DocumentEdit.ApplyRedactions())
        for (page in session.info.pages()) {
            assertWithMessage("$page").that(session.text(page)).doesNotContain(RedactDocument.MARK)
        }
    }

    /** Each mark is looked at by itself: a pattern is no texture because the page has many of them. */
    @Test
    fun manyMarksOverAPatternTakeOutWhatEachCovers() = runTest {
        val session = marked()
        repeat(MANY) { place ->
            val left = 250f + place % 10 * 11
            val top = 385f + place / 10 * 11
            mark(session, Rect(left, top, left + 4, top + 4), TWO)
        }
        session.edit(DocumentEdit.ApplyRedactions())
        assertHoldsNothingMarked(savedAndOpened(session))
    }

    private suspend fun mark(session: DocumentSession, area: Rect, page: PageIndex = ONE) {
        session.edit(DocumentEdit.AddAnnotation(page, AnnotationContent(AnnotationKind.Redact, area, quads = listOf(quadOf(area)))))
    }

    private fun quadOf(area: Rect) = with(area) { Quad(Point(left, top), Point(right, top), Point(left, bottom), Point(right, bottom)) }

    private suspend fun pixels(session: DocumentSession, page: PageIndex): List<Byte> {
        val size = session.pageSize(page)
        return session.render(RenderRequest.wholePage(page, size, 1f)).use { rendered ->
            ByteArray(rendered.pixels.remaining()).also { rendered.pixels.get(it) }.toList()
        }
    }

    private fun DocumentInfo.pages() = (0 until pageCount).map(::PageIndex)

    private companion object {
        val ONE = PageIndex(0)
        val TWO = PageIndex(1)
        val THREE = PageIndex(2)
        val FOUR = PageIndex(3)
        val SPACE = Regex("\\s+")
        const val BYTES_PER_PIXEL = 4
        const val MANY = 20
    }
}
