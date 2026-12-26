// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.storage

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.WholeFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** New files for the reader: whole, or not there at all. */
class WholeFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val files by lazy { MemoryFiles(folder.root) }
    private val whole by lazy { WholeFiles(files, MemoryFolders(files)) }

    @After
    fun nothingIsLeftInPrivateStorage() = assertThat(folder.root.list()).isEmpty()

    @Test
    fun aNewFileGetsWhatWasMadeAndAFreeName() = runTest {
        repeat(2) { round -> whole.create("folder", "a.pdf", PDF) { it.writeText("round $round") } }
        assertThat(files.documents.mapValues { it.value.decodeToString() })
            .containsExactly("folder/a.pdf", "round 0", "folder/a (1).pdf", "round 1")
    }

    @Test
    fun aFileThatDoesNotComeToBeLeavesNothing() = runTest {
        assertFails { whole.create("folder", "a.pdf", PDF) { throw IOException("Not made") } }
        files.failWrites = true
        assertFails { whole.create("folder", "a.pdf", PDF) { it.writeText("made") } }
        files.failWrites = false
        files.failNewFiles = true
        assertFails { whole.create("folder", "a.pdf", PDF) { it.writeText("made") } }
        files.documents[TARGET] = ByteArray(0)
        assertFails { whole.fill(TARGET) { it.writeText("made") } }
        assertThat(files.documents).isEmpty()
    }

    @Test
    fun aFileIsLeftNeitherWhenItsMakingIsCancelled() = runTest {
        files.documents[TARGET] = ByteArray(0)
        val making = CompletableDeferred<File>()
        val job = launch {
            whole.fill(TARGET) {
                making.complete(it)
                CompletableDeferred<Unit>().await()
            }
        }
        making.await()
        job.cancelAndJoin()
        assertThat(files.documents).isEmpty()
    }

    @Test
    fun whatAChosenFileHeldStaysUntilThereIsSomethingInItsPlace() = runTest {
        files.documents[TARGET] = byteArrayOf(1)
        assertFails { whole.fill(TARGET) { throw IOException("Not made") } }
        assertFails { whole.fill(TARGET, refuse = { throw IOException("Refused ${it?.size}") }) { it.writeText("made") } }
        assertThat(files.documents.getValue(TARGET)).isEqualTo(byteArrayOf(1))
        whole.fill(TARGET) { it.writeText("made") }
        assertThat(files.documents.getValue(TARGET).decodeToString()).isEqualTo("made")
    }

    private suspend fun assertFails(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: IOException) {
            return
        }
        fail("Written all the same")
    }

    private companion object {
        const val PDF = "application/pdf"
        const val TARGET = "folder/target.pdf"
    }
}
