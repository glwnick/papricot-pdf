// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class UnsavedEditStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val folder: File get() = File(temporary.root, UnsavedEditStore.FOLDER)

    private fun store(version: Long = 1) = UnsavedEditStore(folder) { version }

    @Test
    fun stepsAddedToAStartedLogAreReadBack() {
        val store = store()
        store.start(URI, FINGERPRINT, listOf(A))
        store.add(URI, B)
        store.add(URI, EditStep.Undo)

        val kept = store().read(URI)!!
        assertThat(kept.fingerprint).isEqualTo(FINGERPRINT)
        assertThat(kept.sameVersion).isTrue()
        assertThat(kept.steps).containsExactly(A, B, EditStep.Undo).inOrder()
        assertThat(store.holds(URI)).isTrue()
        assertThat(store.holds(OTHER)).isFalse()
        assertThat(store.read(OTHER)).isNull()
    }

    @Test
    fun startingAgainReplacesTheLog() {
        val store = store()
        store.start(URI, FINGERPRINT, listOf(A, B))
        store.start(URI, FINGERPRINT.copy(size = 2), listOf(B))
        val kept = store.read(URI)!!
        assertThat(kept.fingerprint.size).isEqualTo(2)
        assertThat(kept.steps).containsExactly(B)
        assertThat(folder.list()).hasLength(1)
    }

    @Test
    fun stepsAreAddedOnlyToALogThisProcessStarted() {
        store().start(URI, FINGERPRINT, listOf(A))
        // The app started again: the old log may end in a step cut short, so nothing is added after it.
        val later = store()
        later.add(URI, B)
        assertThat(later.read(URI)!!.steps).containsExactly(A)
        later.add(OTHER, B)
        assertThat(later.holds(OTHER)).isFalse()
    }

    @Test
    fun aStepCutShortByACrashLeavesTheStepsBefore() {
        val store = store()
        store.start(URI, FINGERPRINT, listOf(A))
        store.add(URI, B)
        val file = folder.listFiles()!!.single()
        RandomAccessFile(file, "rw").use { it.setLength(it.length() - 2) }
        assertThat(store().read(URI)!!.steps).containsExactly(A)
    }

    @Test
    fun aLogOfAnotherInstallIsReadAsSuch() {
        store(version = 1).start(URI, FINGERPRINT, listOf(A))
        val kept = store(version = 2).read(URI)!!
        assertThat(kept.sameVersion).isFalse()
        assertThat(kept.steps).containsExactly(A)
    }

    @Test
    fun deletedAndClearedLogsAreGoneAndTakeNoMoreSteps() {
        val store = store()
        store.start(URI, FINGERPRINT, listOf(A))
        store.start(OTHER, FINGERPRINT, listOf(A))
        store.delete(URI)
        store.add(URI, B)
        assertThat(store.read(URI)).isNull()
        assertThat(store.holds(OTHER)).isTrue()

        store.clear()
        store.add(OTHER, B)
        assertThat(store.read(OTHER)).isNull()
        assertThat(folder.list()).isEmpty()
    }

    @Test
    fun aLogThatCannotBeWrittenLeavesNothing() {
        // A file where the folder should be: nothing can be written into it.
        temporary.root.mkdirs()
        folder.writeText("not a folder")
        val store = store()
        store.start(URI, FINGERPRINT, listOf(A))
        store.add(URI, B)
        assertThat(store.read(URI)).isNull()
        assertThat(store.holds(URI)).isFalse()
    }

    private fun insert(bytes: String) =
        EditStep.Edit(DocumentEdit.InsertPages(ByteArraySource("pages.pdf", bytes.encodeToByteArray()), count = 1, before = 0))

    private fun insertedBy(step: EditStep): String {
        val file = ((step as EditStep.Edit).edit as DocumentEdit.InsertPages).file
        val bytes = ByteArray(file.size.toInt())
        if (bytes.isNotEmpty()) assertThat(file.read(0, bytes, 0, bytes.size)).isEqualTo(bytes.size)
        return bytes.decodeToString()
    }

    @Test
    fun filesPutInAreHeldBesideTheLogAsLongAsIt() {
        val store = store()
        store.start(OTHER, FINGERPRINT, listOf(insert("other")))
        store.start(URI, FINGERPRINT, listOf(insert("first")))
        store.add(URI, insert("second"))
        assertThat(folder.list()).hasLength(5)
        val kept = store().read(URI)!!
        assertThat(kept.steps.map(::insertedBy)).containsExactly("first", "second").inOrder()

        // Started again with what was read from it, as after restoring: a new copy is made before the old ones go.
        store.start(URI, FINGERPRINT, kept.steps.take(1))
        store.add(URI, kept.steps[1])
        kept.close()
        store.read(URI)!!.use { again -> assertThat(again.steps.map(::insertedBy)).containsExactly("first", "second").inOrder() }
        assertThat(folder.list()).hasLength(5)

        store.delete(URI)
        assertThat(folder.list()).hasLength(2)
        store.read(OTHER)!!.use { assertThat(insertedBy(it.steps.single())).isEqualTo("other") }
    }

    @Test
    fun aHeldFileThatIsGoneReadsAsEmpty() {
        store().start(URI, FINGERPRINT, listOf(insert("first")))
        folder.listFiles()!!.single { it.name.endsWith(".pdf") }.delete()
        store().read(URI)!!.use { assertThat(insertedBy(it.steps.single())).isEmpty() }
    }

    @Test
    fun aSharedFileStaysOpenUntilTheLastLetsGo() {
        val file = File(temporary.root, "pages.pdf").apply { writeText("pages") }
        val made = SharedFile(file)
        val shared = made.share()
        made.close()
        assertThat(file.delete()).isTrue()
        assertThat(shared.read(0, ByteArray(5), 0, 5)).isEqualTo(5)
        shared.close()
        assertThrows(IOException::class.java) { shared.read(0, ByteArray(5), 0, 5) }
        assertThrows(IllegalStateException::class.java) { shared.share() }
    }

    @Test
    fun logsAreNamedWithoutTheDocumentsName() {
        store().start("content://downloads/Secret%20plans.pdf", FINGERPRINT, listOf(A))
        assertThat(folder.list()!!.single()).doesNotContain("Secret")
    }

    private companion object {
        const val URI = "content://documents/a.pdf"
        const val OTHER = "content://documents/b.pdf"
        val FINGERPRINT = FileFingerprint(100, 200, "edges")
        val A = EditStep.Edit(DocumentEdit.DeleteAnnotations(PageIndex(0), listOf(AnnotationId(1))))
        val B = EditStep.Edit(DocumentEdit.DeleteAnnotations(PageIndex(1), listOf(AnnotationId(2))), added = null)
    }
}
