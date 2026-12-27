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
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * How every [DocumentEngine] finds what a document holds besides what its pages show, and takes it out
 * (docs/adr/0075-removing-hidden-data.md), checked against `hidden.pdf` ([HiddenDocument]). Subclass it once per engine, like
 * [DocumentSavingContract].
 */
@Suppress("TooManyFunctions")
abstract class HiddenDataContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    protected abstract fun hiddenSource(): DocumentSource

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

    private suspend fun hidden(): DocumentSession = kept(engine.openOrFail(kept(hiddenSource())))

    private suspend fun smoke(): DocumentSession = kept(engine.openOrFail(kept(smokeSource())))

    private fun newFile(): File = File.createTempFile("hidden-", ".pdf", scratchDirectory()).also(files::add)

    /** Saves [session] and opens what it wrote anew; [inFull] says whether it was to be written so. */
    private suspend fun savedAndOpened(session: DocumentSession, inFull: Boolean): DocumentSession {
        val path = newFile()
        val access = RandomAccessFile(path, "rw")
        // The session reads the document from there afterwards, and closes it.
        assertThat(session.save(FileDescriptorFile(path.name, access.fd, access)).incremental).isEqualTo(!inFull)
        val copy = RandomAccessFile(path, "r")
        return kept(engine.openOrFail(kept(FileDescriptorSource(path.name, copy.fd, copy))))
    }

    @Test
    fun everyKindIsFound() = runTest {
        val found = hidden().hiddenData()
        assertThat(found.keys).containsExactlyElementsIn(HiddenData.entries)
        assertThat(found.filterKeys { it in HiddenDocument.FOUND }).isEqualTo(HiddenDocument.FOUND)
    }

    @Test
    fun aKindIsRemovedWithoutTheOthers() = runTest {
        for (kind in HiddenData.entries) {
            val session = hidden()
            val result = session.edit(DocumentEdit.RemoveHiddenData(setOf(kind)))
            assertWithMessage("$kind").that(result.hiddenDataRemoved).isTrue()
            assertWithMessage("$kind").that(result.changedAnything).isTrue()
            assertWithMessage("$kind").that(result.detailsChanged).isEqualTo(kind == HiddenData.Details)
            // Earlier versions go with anything else: they hold it still.
            assertWithMessage("$kind").that(session.hiddenData().keys)
                .containsExactlyElementsIn(HiddenData.entries - kind - HiddenData.EarlierVersions)
        }
    }

    @Test
    fun whatGoesIsNoLongerRead() = runTest {
        val session = hidden()
        val result = session.edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet()))
        assertThat(result.changes.map { it.page }).containsExactly(ONE, TWO)
        assertThat(session.metadata()).isEqualTo(DocumentMetadata())
        for (page in listOf(ONE, TWO)) {
            assertThat(session.annotations(page)).isEmpty()
            assertThat(session.links(page)).isEmpty()
        }
    }

    @Test
    fun thePagesLookAndReadAsTheyDid() = runTest {
        val untouched = hidden()
        val session = hidden()
        // Comments, pinned files and links are seen, or felt, on the page.
        session.edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet() - SEEN))
        for (page in listOf(ONE, TWO)) {
            assertThat(session.text(page)).isEqualTo(untouched.text(page))
            assertThat(pixels(session, page)).isEqualTo(pixels(untouched, page))
        }
    }

    @Test
    fun aRemovalIsOneStepToUndoAndRedo() = runTest {
        val session = hidden()
        val before = session.hiddenData()
        val metadata = session.metadata()
        val annotations = session.annotations(ONE)
        val links = session.links(ONE)
        val look = pixels(session, ONE)

        val state = session.edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet())).state
        assertThat(state).isEqualTo(EditState(canUndo = true, hasUnsavedChanges = true, savesInFull = true))

        val undone = session.undo()
        assertThat(undone.hiddenDataRemoved).isTrue()
        assertThat(undone.state.canUndo).isFalse()
        assertThat(undone.state.savesInFull).isFalse()
        assertThat(session.hiddenData()).isEqualTo(before)
        assertThat(session.metadata()).isEqualTo(metadata)
        assertThat(session.annotations(ONE)).isEqualTo(annotations)
        assertThat(session.links(ONE)).isEqualTo(links)
        assertThat(pixels(session, ONE)).isEqualTo(look)

        assertThat(session.redo().hiddenDataRemoved).isTrue()
        assertThat(session.hiddenData()).isEmpty()
        assertThat(session.links(ONE)).isEmpty()
    }

    @Test
    fun aSavedDocumentHoldsNothingOfIt() = runTest {
        val session = hidden()
        session.edit(DocumentEdit.RemoveHiddenData(HiddenData.entries.toSet()))
        val text = session.text(ONE)
        val saved = savedAndOpened(session, inFull = true)
        assertThat(saved.hiddenData()).isEmpty()
        assertThat(session.hiddenData()).isEmpty()
        assertThat(saved.text(ONE)).isEqualTo(text)
        assertThat(saved.info.repaired).isFalse()
    }

    @Test
    fun earlierVersionsAloneAreRemoved() = runTest {
        val session = hidden()
        val result = session.edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.EarlierVersions)))
        assertThat(result.changes).isEmpty()
        assertThat(result.state).isEqualTo(EditState(canUndo = true, hasUnsavedChanges = true, savesInFull = true))
        val saved = savedAndOpened(session, inFull = true)
        assertThat(saved.hiddenData().keys).containsExactlyElementsIn(HiddenData.entries - HiddenData.EarlierVersions)
    }

    @Test
    fun aSaveThatAppendsKeepsTheEarlierVersion() = runTest {
        val session = smoke()
        assertThat(session.hiddenData()).doesNotContainKey(HiddenData.EarlierVersions)
        session.edit(DocumentEdit.SetDetails("New", "", "", ""))
        assertThat(savedAndOpened(session, inFull = false).hiddenData()).containsEntry(HiddenData.EarlierVersions, 1)
    }

    /** What was there before an unsaved edit, such as a comment deleted just now, would stay in the file under what a save adds. */
    @Test
    fun whatAnUnsavedEditReplacedCountsAsAnEarlierVersion() = runTest {
        val session = smoke()
        session.edit(DocumentEdit.SetDetails("New", "", "", ""))
        assertThat(session.hiddenData()).containsEntry(HiddenData.EarlierVersions, 1)
        session.undo()
        assertThat(session.hiddenData()).doesNotContainKey(HiddenData.EarlierVersions)
        session.redo()

        assertThat(session.edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.EarlierVersions))).changedAnything).isTrue()
        assertThat(session.hiddenData()).doesNotContainKey(HiddenData.EarlierVersions)
        val saved = savedAndOpened(session, inFull = true)
        assertThat(saved.hiddenData()).doesNotContainKey(HiddenData.EarlierVersions)
        assertThat(saved.metadata().title).isEqualTo("New")
    }

    @Test
    fun removingWhatThereIsNoneOfIsNoStep() = runTest {
        val session = smoke()
        val result = session.edit(DocumentEdit.RemoveHiddenData(setOf(HiddenData.Attachments, HiddenData.Layers)))
        assertThat(result.changedAnything).isFalse()
        assertThat(result.state).isEqualTo(EditState.Unchanged)
    }

    private suspend fun pixels(session: DocumentSession, page: PageIndex): List<Byte> {
        val size = session.pageSize(page)
        return session.render(RenderRequest.wholePage(page, size, 1f)).use { rendered ->
            ByteArray(rendered.pixels.remaining()).also { rendered.pixels.get(it) }.toList()
        }
    }

    private companion object {
        val ONE = PageIndex(0)
        val TWO = PageIndex(1)
        val SEEN = setOf(HiddenData.Comments, HiddenData.Attachments, HiddenData.Links)
    }
}
