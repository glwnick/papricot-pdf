// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** How the viewer saves a document's changes, and what it asks and tells (docs/adr/0036-saving.md). */
@RunWith(AndroidJUnit4::class)
class DocumentChangesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "document-changes-test"))
    private val session: DocumentSession = runBlocking {
        (engine.open(FakeDocument(listOf(FakePage(), FakePage())).asSource("report.pdf")) as OpenResult.Opened).session
    }
    private val redrawn = mutableListOf<EditResult>()
    private val changes = DocumentChanges(session, { redrawn += it }, files, REPORT, Dispatchers.IO)

    @After
    fun close() {
        changes.close()
        session.close()
        files.directory.deleteRecursively()
        engine.assertNoLeaks()
    }

    private fun edited() = runBlocking {
        files.documents[REPORT] = ORIGINAL
        changes.learnFile()
        changes.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE))
    }

    @Test
    fun anEditIsDrawnAgainAndMakesTheDocumentUnsaved() {
        val result = edited()
        assertThat(redrawn).containsExactly(result)
        assertThat(changes.writable).isTrue()
        assertThat(changes.hasUnsavedChanges).isTrue()
        assertThat(changes.everEdited).isTrue()
    }

    @Test
    fun aSaveWritesTheFileAndLeavesNothingBehind() = runBlocking {
        edited()
        assertThat(changes.save()).isTrue()
        assertThat(files.documents.getValue(REPORT)).isNotEqualTo(ORIGINAL)
        assertThat(changes.hasUnsavedChanges).isFalse()
        assertThat(changes.saves).isEqualTo(1)
        assertThat(changes.prompt).isNull()
        assertThat(files.directory.list()).isEmpty()
        assertThat(changes.fileSize).isEqualTo(files.documents.getValue(REPORT).size.toLong())
    }

    @Test
    fun aFileChangedByAnotherAppIsNotWrittenAndOffersACopy() = runBlocking {
        edited()
        files.documents[REPORT] = ORIGINAL + byteArrayOf(1)
        assertThat(changes.save()).isFalse()
        assertThat(files.documents.getValue(REPORT)).isEqualTo(ORIGINAL + byteArrayOf(1))
        assertThat(changes.prompt).isEqualTo(ChangesPrompt.Failed(SaveProblem.OriginalChanged))
        assertThat(changes.hasUnsavedChanges).isTrue()

        assertThat(changes.saveCopy(COPY)).isTrue()
        assertThat(changes.uri).isEqualTo(COPY)
        assertThat(changes.hasUnsavedChanges).isFalse()
        assertThat(files.directory.list()).isEmpty()
    }

    @Test
    fun aFailedWriteKeepsTheSavedDocumentAndTryingAgainUsesIt() = runBlocking {
        edited()
        files.failWrites = true
        assertThat(changes.save()).isFalse()
        assertThat(changes.prompt).isEqualTo(ChangesPrompt.Failed(SaveProblem.WriteFailed))
        assertThat(changes.hasUnsavedChanges).isTrue()
        assertThat(files.directory.list()).hasLength(1)
        val kept = files.directory.listFiles()!!.single().readBytes()

        files.failWrites = false
        assertThat(changes.save()).isTrue()
        assertThat(files.documents.getValue(REPORT)).isEqualTo(kept)
        assertThat(files.directory.list()).isEmpty()
    }

    @Test
    fun leavingWithoutChangesAsksNothing() {
        var left = false
        changes.leave { left = true }
        assertThat(left).isTrue()
        assertThat(changes.prompt).isNull()
    }

    @Test
    fun leavingWithChangesAsksAndLeavesOnceDiscarded() {
        edited()
        var left = false
        changes.leave { left = true }
        assertThat(left).isFalse()
        assertThat(changes.prompt).isEqualTo(ChangesPrompt.Leaving)
        changes.discard()
        assertThat(left).isTrue()
        assertThat(files.documents.getValue(REPORT)).isEqualTo(ORIGINAL)
    }

    @Test
    fun leavingWithChangesLeavesOnceSavedButNotWhenTheSaveFails() = runBlocking {
        edited()
        var left = 0
        changes.leave { left++ }
        files.failWrites = true
        changes.save()
        assertThat(left).isEqualTo(0)
        files.failWrites = false
        changes.leave { left++ }
        changes.save()
        assertThat(left).isEqualTo(1)
    }

    @Test
    fun keepingEditingStaysAndForgetsWhereTheReaderWasGoing() = runBlocking {
        edited()
        var left = false
        changes.leave { left = true }
        changes.prompts.dismiss()
        changes.save()
        assertThat(left).isFalse()
        assertThat(changes.prompt).isNull()
    }

    @Test
    fun aDocumentThatCannotBeWrittenSavesOnlyIntoACopy() = runBlocking {
        files.readOnly = true
        edited()
        assertThat(changes.writable).isFalse()
        assertThat(changes.save()).isFalse()
        assertThat(changes.saveCopy(COPY)).isTrue()
        assertThat(files.documents.getValue(COPY)).isNotEmpty()
    }

    @Test
    fun anEngineStoppingWhileSavingIsTheViewersErrorAndTheFileIsUntouched() = runBlocking {
        edited()
        engine.simulateEngineDeath()
        val failure = runCatching { changes.save() }.exceptionOrNull()
        assertThat(failure).isInstanceOf(EngineDiedException::class.java)
        assertThat(files.documents.getValue(REPORT)).isEqualTo(ORIGINAL)
        assertThat(changes.saving).isFalse()
        assertThat(files.directory.list().orEmpty()).isEmpty()
    }

    @Test
    fun aDocumentWithoutSignaturesToBreakNeverAsks() {
        var started = false
        changes.consent.startEditing { started = true }
        assertThat(started).isTrue()
        assertThat(changes.consent.asking).isNull()
    }

    @Test
    fun editsThatBreakSignaturesWaitForTheReader() = runBlocking {
        val signed = (
            engine.open(
                FakeDocument(listOf(FakePage()), repaired = true, signatureCount = 1).asSource("signed.pdf")
            ) as OpenResult.Opened
            )
            .session
        signed.use {
            val signedChanges = DocumentChanges(signed, {}, files, REPORT, Dispatchers.IO)
            assertThat(signedChanges.consent.breaksSignatures).isTrue()
            assertThat(runCatching { signedChanges.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE)) }.exceptionOrNull())
                .isInstanceOf(IllegalStateException::class.java)

            // Cancel: no editing, and nothing left to start later.
            var started = 0
            signedChanges.consent.startEditing { started++ }
            assertThat(signedChanges.consent.asking).isEqualTo(SignatureQuestion.Editing)
            signedChanges.consent.dismiss()
            signedChanges.consent.allow()
            assertThat(started).isEqualTo(0)

            // Accepted once, editing starts and is not asked again.
            signedChanges.consent.startEditing { started++ }
            assertThat(started).isEqualTo(1)
            assertThat(signedChanges.consent.asking).isNull()
            assertThat(signedChanges.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE)).state.hasUnsavedChanges).isTrue()
            signedChanges.close()
        }
    }

    @Test
    fun textOnThePageIsPartOfItOnceSavedAndTheScreenIsTold() = runBlocking {
        edited()
        changes.edit(DocumentEdit.AddAnnotation(PageIndex(1), TEXT))
        val before = changes.steps
        val firstPage = changes.pageVersions.of(0)
        assertThat(changes.save()).isTrue()

        assertThat(session.annotations(PageIndex(1))).isEmpty()
        // The page is read again, as what was read of it still has the text among its annotations.
        assertThat(changes.steps).isEqualTo(before + 1)
        assertThat(changes.pageVersions.of(1)).isEqualTo(changes.steps)
        assertThat(changes.pageVersions.of(0)).isEqualTo(firstPage)
        assertThat(changes.settledText.take()).isTrue()
        assertThat(changes.settledText.take()).isFalse()
        changes.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE))
        assertThat(changes.save()).isTrue()
        assertThat(changes.settledText.take()).isFalse()
    }

    @Test
    fun textOnThePageOfASignedDocumentAsksAsChangingItsPagesDoes() = runBlocking {
        val document = FakeDocument(listOf(FakePage()), signatureCount = 1, signedCount = 1)
        engine.openOrFail(document.asSource("signed.pdf")).use { signed ->
            val changes = DocumentChanges(signed, {}, files, REPORT, Dispatchers.IO)
            changes.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE))
            val adding = DocumentEdit.AddAnnotation(PageIndex(0), TEXT)
            assertThat(runCatching { changes.edit(adding) }.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
            changes.consent.startChangingPages {}
            assertThat(changes.consent.asking).isEqualTo(SignatureQuestion.Pages)
            changes.consent.allow()
            assertThat(changes.edit(adding).added).isNotNull()
            changes.close()
        }
    }

    @Test
    fun theDocumentIsGivenAFontOnceBeforeTheTextThatNeedsIt() = runBlocking {
        val opened = mutableListOf<String>()
        val fonts = object : AddedFonts by AddedFonts.None {
            override fun open(id: String): DocumentSource {
                opened += id
                if (id == GONE) throw IOException("Removed")
                return ByteArraySource(id, ByteArray(1))
            }
        }
        val changes = DocumentChanges(session, {}, files, REPORT, Dispatchers.IO, EditTerms(fonts = fonts))
        changes.edit(DocumentEdit.AddAnnotation(PageIndex(0), TEXT))
        assertThat(opened).isEmpty()
        repeat(2) { changes.edit(DocumentEdit.AddAnnotation(PageIndex(0), TEXT.copy(textStyle = PageTextStyle(PageFont.Added(ID))))) }
        assertThat(opened).containsExactly(ID)
        assertThat(engine.addedFonts).containsExactly(ID)
        // One that was removed since does not keep the text from being written.
        assertThat(
            changes.edit(DocumentEdit.AddAnnotation(PageIndex(0), TEXT.copy(textStyle = PageTextStyle(PageFont.Added(GONE))))).added
        ).isNotNull()
        assertThat(engine.addedFonts).containsExactly(ID)
        changes.close()
    }

    @Test
    fun aSaveThatTurnsOutToBreakSignaturesAsksFirstAndIsMadeAgainOnceAccepted() = runBlocking {
        val signed = (engine.open(FakeDocument(listOf(FakePage()), signatureCount = 1).asSource("signed.pdf")) as OpenResult.Opened).session
        // As if the engine repaired the document while reading it, after it opened.
        val repairedLater = object : DocumentSession by signed {
            override suspend fun editState() = signed.editState().copy(savesInFull = true)
        }
        signed.use {
            val againInto = mutableListOf<String?>()
            val signedChanges = DocumentChanges(repairedLater, {}, files, REPORT, Dispatchers.IO)
            files.documents[REPORT] = ORIGINAL
            signedChanges.learnFile()
            assertThat(signedChanges.consent.breaksSignatures).isFalse()
            signedChanges.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE))

            // Cancelled: nothing written, nothing made again.
            assertThat(signedChanges.save(again = { againInto += null })).isFalse()
            assertThat(signedChanges.consent.asking).isEqualTo(SignatureQuestion.Saving)
            signedChanges.consent.dismiss()
            assertThat(againInto).isEmpty()
            assertThat(files.documents.getValue(REPORT)).isEqualTo(ORIGINAL)

            // Accepted: the same save is made again, and goes through without asking.
            assertThat(signedChanges.saveCopy(COPY, again = { againInto += COPY })).isFalse()
            signedChanges.consent.allow()
            assertThat(againInto).containsExactly(COPY)
            assertThat(signedChanges.saveCopy(COPY)).isTrue()
            assertThat(files.documents.getValue(COPY)).isNotEmpty()
            signedChanges.close()
        }
    }

    @Test
    fun aSaveStoppedOnceTheEngineWroteLeavesNothingBehind() = runBlocking {
        val written = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        // As the isolated engine's save: not cancelled once sent.
        val sent = object : DocumentSession by session {
            override suspend fun save(target: WritableDocumentFile): SaveReport = withContext(NonCancellable) {
                session.save(target).also {
                    written.complete(Unit)
                    goOn.await()
                }
            }
        }
        val sentChanges = DocumentChanges(sent, {}, files, REPORT, Dispatchers.IO)
        files.documents[REPORT] = ORIGINAL
        sentChanges.learnFile()
        sentChanges.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE))
        val saving = launch { sentChanges.save() }
        written.await()
        // The reader leaves the document while it saves.
        saving.cancel()
        goOn.complete(Unit)
        saving.join()
        sentChanges.close()
        assertThat(files.directory.list().orEmpty()).isEmpty()
    }

    @Test
    fun aSaveTheEngineRefusesSaysSoAndLeavesNothingBehind() = runBlocking {
        val refusing = object : DocumentSession by session {
            override suspend fun save(target: WritableDocumentFile): SaveReport = error("Not a PDF")
        }
        val refusingChanges = DocumentChanges(refusing, {}, files, REPORT, Dispatchers.IO)
        files.documents[REPORT] = ORIGINAL
        refusingChanges.learnFile()
        refusingChanges.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE))
        assertThat(refusingChanges.save()).isFalse()
        assertThat(refusingChanges.prompt).isEqualTo(ChangesPrompt.Failed(SaveProblem.NotWritten))
        assertThat(files.directory.list().orEmpty()).isEmpty()
        refusingChanges.close()
    }

    @Test
    fun takingBackTheLastChangeLeavesAnEditMadeSinceAsItIs() = runBlocking {
        var held: CompletableDeferred<Unit>? = null
        val slow = object : DocumentSession by session {
            override suspend fun edit(edit: DocumentEdit, scripts: FormScripts): EditResult {
                held?.await()
                return session.edit(edit, scripts)
            }
        }
        val slowChanges = DocumentChanges(slow, {}, files, REPORT, Dispatchers.IO)
        val file = ShownFile(DocumentProperties("report.pdf", 3, session.info), slowChanges, this, toolsOf(files), {}) { _, _ -> }
        files.documents[REPORT] = ORIGINAL
        slowChanges.learnFile()
        file.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE))
        val last = slowChanges.steps

        // Undo is chosen for the note while a later edit is on its way to the engine.
        held = CompletableDeferred()
        val later = async { file.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE.copy(text = "Later"))) }
        yield()
        val undone = async { file.undoIfLast(last) }
        yield()
        held.complete(Unit)
        later.await()
        undone.await()

        assertThat(session.annotations(PageIndex(0)).map { it.content.text }).containsExactly("A note", "Later").inOrder()
        slowChanges.close()
    }

    private companion object {
        const val ID = "0a1b"
        const val GONE = "2c3d"
        val TEXT =
            AnnotationContent(
                AnnotationKind.PageText,
                Rect(50f, 50f, 250f, 70f),
                text = "Typed",
                fontSize = 12f,
                textStyle = PageTextStyle()
            )
        const val REPORT = "content://documents/report.pdf"
        const val COPY = "content://documents/copy.pdf"
        val ORIGINAL = byteArrayOf(1, 2, 3)
        val NOTE = AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(10f, 10f, 30f, 30f), text = "A note")
    }
}
