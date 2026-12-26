// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.storage.EditStep
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.KeptEdits
import eu.gn33.papricot.core.storage.SharedFile
import eu.gn33.papricot.core.storage.UnsavedEditStore
import eu.gn33.papricot.core.storage.UnsavedEdits
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** How the viewer keeps unsaved edits and offers them back (docs/adr/0037-unsaved-edits.md). */
@RunWith(AndroidJUnit4::class)
class UnsavedEditsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "unsaved-edits-test")).apply { documents[REPORT] = ORIGINAL }
    private val kept = StoredUnsavedEdits(File(context.cacheDir, "unsaved-edits-test-log"))
    private val opened = mutableListOf<Pair<DocumentChanges, DocumentSession>>()

    @After
    fun close() {
        for ((changes, session) in opened) {
            changes.close()
            session.close()
        }
        files.directory.deleteRecursively()
        kept.clear()
        engine.assertNoLeaks()
    }

    /**
     * The report opened as the viewer opens it, the history knowing it; nothing kept yet if [learn] is false. The viewer
     * reads it through [through] the session.
     */
    private fun open(learn: Boolean = true, through: (DocumentSession) -> DocumentSession = { it }): DocumentChanges = runBlocking {
        val session = (engine.open(FormsDocument.fake.asSource("report.pdf")) as OpenResult.Opened).session
        val changes = DocumentChanges(through(session), {}, files, REPORT, Dispatchers.IO, EditTerms(kept))
        opened += changes to session
        if (learn) settle(changes)
        changes
    }

    /** What the viewer does once the document shows: learns its file, then, the history knowing it, offers its edits. */
    private suspend fun settle(changes: DocumentChanges) {
        changes.learnFile()
        changes.keeper.offer(edited = changes.everEdited)
    }

    /** Leaves the document as a stopped app does: without saving or discarding. */
    private fun stop(changes: DocumentChanges) {
        val index = opened.indexOfFirst { it.first === changes }
        val (_, session) = opened.removeAt(index)
        changes.close()
        session.close()
    }

    private fun DocumentChanges.widget(id: WidgetId) = runBlocking {
        opened.first { it.first === this@widget }.second.formWidgets(PAGE).single { it.id == id }
    }

    private fun DocumentChanges.annotations(page: Int = 0) = runBlocking {
        opened.first { it.first === this@annotations }.second.annotations(PageIndex(page)).map { it.content.text }
    }

    @Test
    fun editsUndoAndRedoAreKeptAsTheyAreMade() = runBlocking<Unit> {
        val changes = open()
        val added = changes.edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).added
        changes.undo()
        changes.redo()

        val log = kept.kept(REPORT)!!
        assertThat(log.fingerprint).isEqualTo(files.fingerprint(REPORT))
        assertThat(log.steps).containsExactly(
            EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE), added),
            EditStep.Undo,
            EditStep.Redo,
        ).inOrder()
    }

    @Test
    fun editsMadeBeforeTheHistoryKnowsTheDocumentWaitForIt() = runBlocking<Unit> {
        val changes = open(learn = false)
        changes.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
        assertThat(kept.kept(REPORT)).isNull()

        settle(changes)
        assertThat(kept.kept(REPORT)!!.steps).hasSize(1)
    }

    @Test
    fun keptEditsAreOfferedOnTheNextOpenAndRestored() = runBlocking<Unit> {
        val first = open()
        val note = first.edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).added!!
        first.edit(DocumentEdit.AddAnnotation(PAGE, NOTE.copy(text = "A reply", inReplyTo = note)))
        first.edit(DocumentEdit.ChangeAnnotation(PAGE, note, NOTE.copy(text = "Changed")))
        first.edit(DocumentEdit.AddAnnotation(PageIndex(1), NOTE.copy(text = "Undone")))
        first.undo()
        stop(first)

        val second = open()
        assertThat(second.prompt).isEqualTo(ChangesPrompt.Restore)
        assertThat(second.hasUnsavedChanges).isFalse()
        second.restore()

        assertThat(second.prompt).isNull()
        assertThat(second.annotations()).containsExactly("Changed", "A reply").inOrder()
        assertThat(second.annotations(page = 1)).isEmpty()
        assertThat(second.hasUnsavedChanges).isTrue()
        // Kept again as restored, and each restored edit is a step undo takes back.
        assertThat(kept.kept(REPORT)!!.steps).hasSize(3)
        second.undo()
        assertThat(second.annotations()).containsExactly("A note", "A reply").inOrder()
        assertThat(kept.kept(REPORT)!!.steps.last()).isEqualTo(EditStep.Undo)
    }

    @Test
    fun changedPagesAreRestoredInOrderWithTheOtherEdits() = runBlocking<Unit> {
        val first = open()
        val note = first.edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).added!!
        first.edit(DocumentEdit.DuplicatePages(listOf(PAGE)))
        first.edit(DocumentEdit.MovePages(listOf(PAGE), before = first.session.pageCount))
        val last = PageIndex(first.session.pageCount - 1)
        // The copy is first now, and its note is one of its own.
        val copy = first.session.annotations(PAGE).single { it.content.text == NOTE.text }.id
        assertThat(copy).isNotEqualTo(note)
        first.edit(DocumentEdit.ChangeAnnotation(PAGE, copy, NOTE.copy(text = "On the copy")))
        first.edit(DocumentEdit.ChangeAnnotation(last, note, NOTE.copy(text = "On the original")))
        val pageCount = first.session.pageCount
        stop(first)

        val second = open()
        assertThat(second.prompt).isEqualTo(ChangesPrompt.Restore)
        second.restore()
        assertThat(second.session.pageCount).isEqualTo(pageCount)
        assertThat(second.annotations()).contains("On the copy")
        assertThat(second.annotations(page = last.value)).contains("On the original")
        assertThat(second.pageIds.inFile(0)).isNull()
        assertThat(second.pageIds.inFile(last.value)).isEqualTo(0)
    }

    @Test
    fun pagesOfAnotherFileAreRestoredWithWhatWasDoneOnThem() = runBlocking<Unit> {
        val first = open()
        val file = files.newSaveFile()
        RandomAccessFile(file, "rw").use { access ->
            first.session.extractPages(listOf(PAGE), FileDescriptorFile(file.name, access.fd, access))
        }
        val pageCount = first.session.pageCount
        SharedFile(file).use { first.edit(DocumentEdit.InsertPages(it, count = 1, before = 0)) }
        // The file may go: what was put in is kept.
        assertThat(file.delete()).isTrue()
        val email = first.session.formWidgets(PAGE).single { it.name.startsWith(FormsDocument.EMAIL.name) }
        assertThat(email.id).isNotEqualTo(FormsDocument.EMAIL.id)
        first.edit(DocumentEdit.FillField(PAGE, email.id, "dana@example.org"))
        stop(first)

        val second = open()
        assertThat(second.prompt).isEqualTo(ChangesPrompt.Restore)
        second.restore()
        assertThat(second.prompt).isNull()
        assertThat(second.session.pageCount).isEqualTo(pageCount + 1)
        assertThat(second.session.formWidgets(PAGE).single { it.name == email.name }.value).isEqualTo("dana@example.org")
        val own = second.session.formWidgets(PageIndex(1)).single { it.id == FormsDocument.EMAIL.id }
        assertThat(own.value).isEqualTo(FormsDocument.EMAIL.value)
    }

    @Test
    fun filledFieldsAreKeptAndRestored() = runBlocking<Unit> {
        val first = open()
        first.edit(DocumentEdit.FillField(PAGE, FormsDocument.EMAIL.id, "dana@example.org"))
        first.edit(DocumentEdit.ToggleField(PAGE, FormsDocument.AGREE.id))
        stop(first)

        val second = open()
        assertThat(second.prompt).isEqualTo(ChangesPrompt.Restore)
        second.restore()
        assertThat(second.widget(FormsDocument.EMAIL.id).value).isEqualTo("dana@example.org")
        assertThat(second.widget(FormsDocument.AGREE.id).isOn).isTrue()
    }

    @Test
    fun aPasswordTypedInKeepsNothingUntilTheDocumentIsSaved() = runBlocking<Unit> {
        val changes = open()
        changes.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
        assertThat(kept.kept(REPORT)).isNotNull()

        changes.edit(DocumentEdit.FillField(PAGE, FormsDocument.PIN.id, "4711", isPassword = true))
        assertThat(kept.kept(REPORT)).isNull()
        changes.edit(DocumentEdit.FillField(PAGE, FormsDocument.EMAIL.id, "dana@example.org"))
        changes.undo()
        assertThat(kept.kept(REPORT)).isNull()

        assertThat(changes.save()).isTrue()
        val after = DocumentEdit.AddAnnotation(PAGE, NOTE.copy(text = "After saving"))
        val added = changes.edit(after).added
        assertThat(kept.kept(REPORT)!!.steps).containsExactly(EditStep.Edit(after, added))
    }

    @Test
    fun aPasswordTypedInBeforeTheHistoryKnowsTheDocumentIsNotKept() = runBlocking<Unit> {
        val changes = open(learn = false)
        changes.edit(DocumentEdit.FillField(PAGE, FormsDocument.PIN.id, "4711", isPassword = true))
        settle(changes)
        assertThat(kept.kept(REPORT)).isNull()
    }

    @Test
    fun discardingTheOfferForgetsTheEdits() = runBlocking<Unit> {
        open().edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).also { stop(opened.single().first) }
        val second = open()
        second.keeper.discardOffered()
        assertThat(second.prompt).isNull()
        assertThat(kept.kept(REPORT)).isNull()
        assertThat(second.annotations()).isEmpty()
    }

    @Test
    fun puttingTheOfferOffKeepsTheEditsUntilANewEditReplacesThem() = runBlocking<Unit> {
        open().edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).also { stop(opened.single().first) }
        val second = open()
        second.keeper.keepOffered()
        assertThat(second.prompt).isNull()
        assertThat(kept.kept(REPORT)!!.steps).hasSize(1)
        stop(second)

        val third = open()
        assertThat(third.prompt).isEqualTo(ChangesPrompt.Restore)
        third.keeper.keepOffered()
        val replacing = DocumentEdit.AddAnnotation(PAGE, NOTE.copy(text = "New"))
        val added = third.edit(replacing).added
        assertThat(kept.kept(REPORT)!!.steps).containsExactly(EditStep.Edit(replacing, added))
    }

    @Test
    fun editsMadeToAFileThatChangedSinceAreNotRestored() = runBlocking<Unit> {
        open().edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).also { stop(opened.single().first) }
        files.documents[REPORT] = ORIGINAL + byteArrayOf(9)
        val second = open()
        assertThat(second.prompt).isEqualTo(ChangesPrompt.NotRestored(NotRestoredReason.FileChanged))
        assertThat(kept.kept(REPORT)).isNull()
        assertThat(second.annotations()).isEmpty()
    }

    @Test
    fun editsKeptByAnotherVersionOfTheAppAreNotRestored() = runBlocking<Unit> {
        open().edit(DocumentEdit.AddAnnotation(PAGE, NOTE)).also { stop(opened.single().first) }
        kept.sameVersion = false
        val second = open()
        assertThat(second.prompt).isEqualTo(ChangesPrompt.NotRestored(NotRestoredReason.OtherVersion))
        assertThat(kept.kept(REPORT)).isNull()
    }

    @Test
    fun anEditTheEngineRefusesStopsTheRestoreAndSaysSo() = runBlocking<Unit> {
        val first = open()
        first.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
        stop(first)
        // A step no engine takes: an annotation that is not on the page.
        kept.add(REPORT, EditStep.Edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(999)))))
        kept.add(REPORT, EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE.copy(text = "After"))))

        val second = open()
        second.restore()
        assertThat(second.prompt).isEqualTo(ChangesPrompt.NotRestored(NotRestoredReason.Incomplete))
        assertThat(second.annotations()).containsExactly("A note")
        assertThat(kept.kept(REPORT)!!.steps).hasSize(1)
    }

    @Test
    fun savingOrDiscardingForgetsTheEdits() = runBlocking<Unit> {
        val changes = open()
        changes.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
        assertThat(changes.save()).isTrue()
        assertThat(kept.kept(REPORT)).isNull()

        // A new edit starts a log on the file as saved.
        changes.edit(DocumentEdit.AddAnnotation(PAGE, NOTE.copy(text = "Second")))
        assertThat(kept.kept(REPORT)!!.fingerprint).isEqualTo(files.fingerprint(REPORT))
        changes.discard()
        assertThat(kept.kept(REPORT)).isNull()
    }

    @Test
    fun aSaveThatDidNotReachTheFileIsMadeAgainWhenRestored() = runBlocking<Unit> {
        val first = open()
        first.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
        files.failWrites = true
        assertThat(first.save()).isFalse()
        first.edit(DocumentEdit.AddAnnotation(PAGE, NOTE.copy(text = "After the save")))
        assertThat(kept.kept(REPORT)!!.steps.map { it::class }).containsExactly(
            EditStep.Edit::class,
            EditStep.SavedAside::class,
            EditStep.Edit::class,
        ).inOrder()
        stop(first)
        files.failWrites = false

        val second = open()
        second.restore()
        assertThat(second.annotations()).containsExactly("A note", "After the save").inOrder()
        // Undo stops at the save, as it did before.
        second.undo()
        assertThat(second.editState.canUndo).isFalse()
        assertThat(second.hasUnsavedChanges).isTrue()
        assertThat(second.save()).isTrue()
        assertThat(kept.kept(REPORT)).isNull()
    }

    @Test
    fun anEditMadeWhileTheDocumentIsSavingIsKeptAfterTheSave() = runBlocking<Unit> {
        val written = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        // The engine has written the document, and the save is on its way to the reader's file.
        val changes = open { session ->
            object : DocumentSession by session {
                override suspend fun save(target: WritableDocumentFile): SaveReport = session.save(target).also {
                    written.complete(Unit)
                    goOn.await()
                }
            }
        }
        changes.edit(DocumentEdit.AddAnnotation(PAGE, NOTE))
        val saved = async { changes.save() }
        written.await()
        val late = DocumentEdit.AddAnnotation(PAGE, NOTE.copy(text = "While saving"))
        val edited = async { changes.edit(late) }
        yield()
        goOn.complete(Unit)
        assertThat(saved.await()).isTrue()
        val added = edited.await().added

        // The file has the first note only; the second is kept, as it is not in the file.
        assertThat(changes.hasUnsavedChanges).isTrue()
        assertThat(kept.kept(REPORT)!!.steps).containsExactly(EditStep.Edit(late, added))
    }

    /** Edits kept as [UnsavedEdits] keeps them for a document the history keeps, but written at once. */
    private class StoredUnsavedEdits(private val folder: File) : UnsavedEdits {
        var sameVersion = true
        private val store = UnsavedEditStore(folder) { 1 }

        override suspend fun kept(uri: String): KeptEdits? = store.read(uri)?.let { KeptEdits(it.fingerprint, sameVersion, it.steps) }

        override fun start(uri: String, fingerprint: FileFingerprint, steps: List<EditStep>) = store.start(uri, fingerprint, steps)

        override fun add(uri: String, step: EditStep) = store.add(uri, step)

        override fun forget(uri: String) = store.delete(uri)

        fun clear() {
            val _ = folder.deleteRecursively()
        }
    }

    private companion object {
        const val REPORT = "content://documents/report.pdf"
        val ORIGINAL = byteArrayOf(1, 2, 3)
        val PAGE = PageIndex(0)
        val NOTE = AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(10f, 10f, 30f, 30f), text = "A note")
    }
}
