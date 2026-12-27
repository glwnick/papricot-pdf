// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * How every [DocumentEngine] writes a document for a printer (docs/adr/0028-print.md), checked against `annotations.pdf`
 * ([AnnotationsDocument]), `forms.pdf` ([FormsDocument]) and `smoke.pdf` ([SmokeDocument]). Subclass it once per engine, like
 * [DocumentSavingContract].
 */
@Suppress("TooManyFunctions")
abstract class DocumentPrintingContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of [asset], of which [fake] is what the fake engine opens. */
    protected abstract fun source(asset: String, fake: FakeDocument): DocumentSource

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

    private fun newFile(): File = File.createTempFile("print-", ".pdf", scratchDirectory()).also(files::add)

    private suspend fun open(asset: String, fake: FakeDocument): DocumentSession = kept(engine.openOrFail(kept(source(asset, fake))))

    /** What [session] writes for a printer, opened. */
    private suspend fun printed(session: DocumentSession, annotations: Boolean = true): DocumentSession {
        val path = newFile()
        writable(newFile()).use { work -> writable(path).use { session.writeForPrint(work, it, annotations) } }
        val access = RandomAccessFile(path, "r")
        return kept(engine.openOrFail(kept(FileDescriptorSource(path.name, access.fd, access))))
    }

    private fun writable(path: File) = RandomAccessFile(path, "rw").let { FileDescriptorFile(path.name, it.fd, it) }

    @Test
    fun annotationsArePartOfThePagesAndLookAsTheyDid() = runTest {
        val session = open(AnnotationsDocument.ASSET, AnnotationsDocument.fake)
        session.edit(DocumentEdit.AddAnnotation(ONE, ADDED))
        val before = session.annotations(ONE)

        val printed = printed(session)

        for (page in listOf(ONE, TWO)) {
            assertThat(printed.annotations(page)).isEmpty()
            assertSameLook(printed, session, page)
        }
        // The session goes on with its annotations and its unsaved edit.
        assertThat(session.annotations(ONE)).isEqualTo(before)
        assertThat(session.editState().hasUnsavedChanges).isTrue()
        session.undo()
        assertThat(session.annotations(ONE)).hasSize(before.size - 1)
        assertThat(session.redo().state.hasUnsavedChanges).isTrue()
    }

    @Test
    fun annotationsCanBeLeftOut() = runTest {
        val session = open(AnnotationsDocument.ASSET, AnnotationsDocument.fake)
        val printed = printed(session, annotations = false)
        assertThat(printed.annotations(ONE)).isEmpty()
        assertThat(printed.hiddenData()).doesNotContainKey(HiddenData.Comments)
        val inSquare = AnnotationsDocument.SQUARE.content.bounds
        assertThat(redIn(session, inSquare)).isLessThan(TINTED)
        assertThat(redIn(printed, inSquare)).isEqualTo(BYTE)
    }

    @Test
    fun whatIsFilledInIsPartOfThePages() = runTest {
        val session = open(FormsDocument.ASSET, FormsDocument.fake)
        session.edit(DocumentEdit.FillField(ONE, FormsDocument.NAME.id, "Sam Cohen"))
        val printed = printed(session)
        // The empty place to sign is not for paper.
        for (page in listOf(ONE, TWO)) assertThat(printed.formWidgets(page)).isEmpty()
        assertSameLook(printed, session, TWO)
        assertThat(session.formWidgets(ONE).first { it.id == FormsDocument.NAME.id }.value).isEqualTo("Sam Cohen")
    }

    @Test
    fun aProtectedDocumentIsWrittenWithoutItsPassword() = runTest {
        val source = kept(source(SmokeDocument.PROTECTED_ASSET, SmokeDocument.fakeProtected))
        val session = kept(engine.openOrFail(source, DocumentPassword(SmokeDocument.PASSWORD)))
        val printed = printed(session)
        assertThat(printed.info.security).isEqualTo(DocumentSecurity())
        assertThat(printed.pageCount).isEqualTo(session.pageCount)
        assertThat(printed.text(ONE)).isEqualTo(session.text(ONE))
    }

    @Test
    fun onlyADocumentWithNothingOverItsPagesIsPrintedAsItIs() = runTest {
        assertThat(open(SmokeDocument.ASSET, SmokeDocument.fake).hasMoreThanPages()).isFalse()
        assertThat(open(AnnotationsDocument.ASSET, AnnotationsDocument.fake).hasMoreThanPages()).isTrue()
        val form = open(FormsDocument.ASSET, FormsDocument.fake)
        assertThat(form.hasMoreThanPages()).isTrue()
        assertThat(printed(form).hasMoreThanPages()).isFalse()
    }

    /** How red the middle of [area] on page one is: the square there is blue inside, over white paper. */
    private suspend fun redIn(session: DocumentSession, area: Rect): Int {
        val x = ((area.left + area.right) / 2).toInt()
        val y = ((area.top + area.bottom) / 2).toInt()
        return session.render(RenderRequest.wholePage(ONE, session.pageSize(ONE), zoom = 1f)).use {
            it.bytes()[(y * it.width + x) * CHANNELS].toInt() and BYTE
        }
    }

    private suspend fun assertSameLook(actual: DocumentSession, expected: DocumentSession, page: PageIndex) {
        val (now, before) = listOf(actual, expected).map { session ->
            session.render(RenderRequest.wholePage(page, session.pageSize(page), zoom = 1f)).use { it.bytes() }
        }
        assertWithMessage("size of page ${page.number}").that(now.size).isEqualTo(before.size)
        val differing = now.indices.count { abs((now[it].toInt() and BYTE) - (before[it].toInt() and BYTE)) > CHANNEL_TOLERANCE }
        assertWithMessage("page ${page.number}: channels that differ").that(differing).isAtMost(now.size / DIFFERING_SHARE)
    }

    private companion object {
        val ONE = PageIndex(0)
        val TWO = PageIndex(1)
        val ADDED = AnnotationContent(AnnotationKind.Square, Rect(400f, 700f, 450f, 750f), color = 0xFF0000, interiorColor = 0x00FF00)
        const val CHANNELS = 4
        const val BYTE = 0xFF
        const val TINTED = 200
        const val CHANNEL_TOLERANCE = 24
        const val DIFFERING_SHARE = 2_000
    }
}
