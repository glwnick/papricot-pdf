// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * What every engine does with text added to pages (docs/adr/0079-text-on-pages.md): until the document is saved it is moved,
 * changed and undone as an annotation is, and in every file written it is part of its page.
 */
@Suppress("TooManyFunctions")
abstract class PageTextContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** A private directory for the files written; emptied after each test. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    private val engine: DocumentEngine by lazy { createEngine() }
    private val closeables = mutableListOf<AutoCloseable>()
    private val files = mutableListOf<File>()

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        files.forEach { it.delete() }
        verifyAfterTest()
    }

    private suspend fun open(): DocumentSession =
        engine.openOrFail(smokeSource().also(closeables::add)).also(closeables::add)

    private fun newFile(): Pair<FileDescriptorFile, File> {
        val path = File.createTempFile("text-", ".pdf", scratchDirectory()).also(files::add)
        val access = RandomAccessFile(path, "rw")
        return FileDescriptorFile(path.name, access.fd, access) to path
    }

    private suspend fun reopened(path: File): DocumentSession {
        val access = RandomAccessFile(path, "r")
        return engine.openOrFail(FileDescriptorSource(path.name, access.fd, access).also(closeables::add)).also(closeables::add)
    }

    /** What [write] writes, opened. */
    private suspend fun written(write: suspend (FileDescriptorFile) -> Unit): DocumentSession {
        val (file, path) = newFile()
        file.use { write(it) }
        return reopened(path)
    }

    private suspend fun DocumentSession.add(content: AnnotationContent): AnnotationId =
        checkNotNull(edit(DocumentEdit.AddAnnotation(PAGE, content)).added)

    private suspend fun DocumentSession.only(): Annotation = annotations(PAGE).single()

    @Test
    fun textIsAddedMovedChangedAndDeletedInStepsThatAreTakenBack() = runTest {
        val session = open()
        val result = session.edit(DocumentEdit.AddAnnotation(PAGE, TEXT))
        val id = checkNotNull(result.added)
        val added = session.only()
        assertThat(added.id).isEqualTo(id)
        assertThat(added.content).isEqualTo(TEXT.normalized().copy(bounds = added.content.bounds))
        assertThat(result.changes.single().areas.any { it.coversNear(added.content.bounds, NEAR) }).isTrue()

        session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(id), Placement.by(20f, 30f)))
        assertNear(session.only().content.bounds, Placement.by(20f, 30f).map(added.content.bounds))
        assertThat(session.only().content.textStyle).isEqualTo(added.content.textStyle)

        val changed = TEXT.copy(text = "Other words", color = 0x1565C0, fontSize = 24f, textStyle = PageTextStyle(SERIF, italic = true))
        session.edit(DocumentEdit.ChangeAnnotation(PAGE, id, changed))
        assertThat(session.only().content.copy(bounds = TEXT.bounds)).isEqualTo(changed.normalized())

        session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(id)))
        assertThat(session.annotations(PAGE)).isEmpty()
        repeat(3) { session.undo() }
        assertThat(session.only().content).isEqualTo(added.content)
        session.undo()
        assertThat(session.annotations(PAGE)).isEmpty()
        session.redo()
        assertThat(session.only().content).isEqualTo(added.content)
    }

    @Test
    fun theBoxFitsTheTextAndKeepsTheSideItsLinesStandAt() = runTest {
        val session = open()
        val given = TEXT.bounds
        suspend fun boxOf(text: String, alignment: TextAlignment): Rect {
            val id = session.add(TEXT.copy(text = text, textStyle = PageTextStyle(alignment = alignment)))
            return session.annotations(PAGE).single { it.id == id }.content.bounds.also { box ->
                assertWithMessage("$text at $alignment").that(box.width).isLessThan(given.width / 2)
                assertThat(box.top).isWithin(NEAR).of(given.top)
                assertThat(box.height).isWithin(NEAR).of(TEXT.fontSize * PageTextStyle.LINE_HEIGHT)
            }
        }
        for ((text, startsLeft) in listOf("Words" to true, "\u05DE\u05D9\u05DC\u05D9\u05DD" to false)) {
            val start = boxOf(text, TextAlignment.Start)
            val end = boxOf(text, TextAlignment.End)
            val (left, right) = if (startsLeft) start to end else end to start
            assertThat(left.left).isWithin(NEAR).of(given.left)
            assertThat(right.right).isWithin(NEAR).of(given.right)
            val center = boxOf(text, TextAlignment.Center)
            assertThat(center.left + center.right).isWithin(2 * NEAR).of(given.left + given.right)
        }
    }

    @Test
    fun textMadeNarrowerBreaksIntoMoreLines() = runTest {
        val session = open()
        val id = session.add(TEXT)
        val before = session.only().content.bounds
        val narrower = before.copy(right = before.left + before.width * 0.6f)
        session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(id), Placement(before, narrower)))
        val after = session.only().content.bounds
        assertThat(after.width).isWithin(NEAR).of(narrower.width)
        assertThat(after.height).isWithin(NEAR).of(2 * before.height)

        session.edit(DocumentEdit.RestyleAnnotations(PAGE, listOf(id), color = 0xD32F2F, opacity = 0.5f))
        assertThat(session.only().content.color).isEqualTo(0xD32F2F)
        assertThat(session.only().content.opacity).isEqualTo(1f)
        assertNear(session.only().content.bounds, after)
    }

    @Test
    fun aSaveMakesTextPartOfItsPageWhereItWas() = runTest {
        val session = open()
        val id = session.add(TEXT)
        val box = session.only().content.bounds
        assertThat(session.search(PAGE, SearchQuery(WORD))).isEmpty()

        val (file, path) = newFile()
        val report = session.save(file)
        assertThat(report.settled).containsExactly(PAGE)
        for (saved in listOf(session, reopened(path))) {
            assertThat(saved.annotations(PAGE)).isEmpty()
            assertFound(saved, box)
        }
        assertThat(session.editState().canUndo).isFalse()
        assertThrowsSuspending<IllegalArgumentException> { session.edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(id))) }

        val again = session.save(newFile().first)
        assertThat(again.settled).isEmpty()
        assertFound(session, box)
    }

    @Test
    fun textOnACopiedPageIsPartOfItToo() = runTest {
        val session = open()
        session.add(TEXT)
        val box = session.only().content.bounds
        session.edit(DocumentEdit.DuplicatePages(listOf(PAGE)))
        val copy = PageIndex(PAGE.value + 1)
        assertThat(session.annotations(copy)).hasSize(1)

        val report = session.save(newFile().first)
        assertThat(report.settled).containsExactly(PAGE, copy)
        for (page in report.settled) {
            assertThat(session.annotations(page)).isEmpty()
            assertFound(session, box, page)
        }
    }

    @Test
    fun writingAnotherFileLeavesTheTextAsItIs() = runTest {
        val session = open()
        val id = session.add(TEXT)
        session.edit(DocumentEdit.MoveAnnotations(PAGE, listOf(id), Placement.by(0f, 40f)))
        session.undo()
        val before = session.only()
        val writes = listOf<suspend (FileDescriptorFile) -> Unit>(
            { session.extractPages(listOf(PAGE), it) },
            { assertThat(session.protect(Protection.None, it)).isTrue() },
            { file ->
                val new = engine.create(file)
                new.use {
                    it.add(session, null)
                    it.finish()
                }
            },
        )
        for (write in writes) {
            val other = written(write)
            assertThat(other.annotations(PAGE)).isEmpty()
            assertFound(other, before.content.bounds)

            assertThat(session.only()).isEqualTo(before)
            assertThat(session.search(PAGE, SearchQuery(WORD))).isEmpty()
            session.redo()
            assertNear(session.only().content.bounds, Placement.by(0f, 40f).map(before.content.bounds))
            session.undo()
            assertThat(session.only()).isEqualTo(before)
        }
    }

    @Test
    fun textKeepsTheFontItWasGivenWhetherOrNotTheDocumentKnowsIt() = runTest {
        val session = open()
        val fonts = BundledFont.entries.map { PageFont.Bundled(it) } + PageFont.Added("0a1b2c")
        for (font in fonts) {
            for ((bold, italic) in listOf(false to false, true to false, false to true, true to true)) {
                val style = PageTextStyle(font, bold, italic, TextAlignment.Center)
                val id = session.add(TEXT.copy(textStyle = style))
                assertThat(session.annotations(PAGE).single { it.id == id }.content.textStyle).isEqualTo(style)
            }
        }
    }

    @Test
    fun aFontThatCannotBeReadIsRefused() = runTest {
        val session = open()
        val (empty, _) = newFile()
        assertThrowsSuspending<IOException> { empty.use { session.addFont("0a1b2c", it) } }
    }

    @Test
    fun addedTextIsNoComment() = runTest {
        val session = open()
        val before = session.hiddenData()[HiddenData.Comments]
        session.add(TEXT)
        assertThat(session.hiddenData()[HiddenData.Comments]).isEqualTo(before)
        session.edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.Comments, HiddenData.EarlierVersions)))
        assertThat(session.annotations(PAGE)).hasSize(1)
    }

    private suspend fun assertFound(session: DocumentSession, box: Rect, page: PageIndex = PAGE) {
        val hit = session.search(page, SearchQuery(WORD)).single()
        for (quad in hit.quads) {
            for (corner in listOf(quad.upperLeft, quad.lowerRight)) {
                assertWithMessage(
                    "$corner in $box"
                ).that(Rect(corner.x, corner.y, corner.x, corner.y).let { box.coversNear(it, 1f) }).isTrue()
            }
        }
    }

    private fun assertNear(actual: Rect, expected: Rect) =
        assertWithMessage("$actual is $expected").that(actual.coversNear(expected, NEAR) && expected.coversNear(actual, NEAR)).isTrue()

    private companion object {
        val PAGE = PageIndex(0)
        const val WORD = "Marmalade"
        val SERIF = PageFont.Bundled(BundledFont.Serif)
        val TEXT = AnnotationContent(
            kind = AnnotationKind.PageText,
            bounds = Rect(100f, 500f, 500f, 520f),
            text = "$WORD on toast",
            fontSize = 14f,
            textStyle = PageTextStyle(bold = true),
        )
        const val NEAR = 0.1f
    }
}
