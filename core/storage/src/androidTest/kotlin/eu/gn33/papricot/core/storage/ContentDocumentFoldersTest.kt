// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** New files in folders of other apps (docs/adr/0069-extracting-and-splitting.md). */
@RunWith(AndroidJUnit4::class)
class ContentDocumentFoldersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folders = ContentDocumentFolders(context)
    private val files = ContentDocumentFiles(context)
    private val directory = FolderDocumentsProvider.directory(context)
    private val folder = File(directory, FolderDocumentsProvider.FOLDER)

    @Before
    fun makeFolder() {
        directory.deleteRecursively()
        check(folder.mkdirs())
    }

    @After
    fun tidy() {
        directory.deleteRecursively()
    }

    private fun create(place: String = FolderDocumentsProvider.FOLDER) =
        runBlocking { folders.create(FolderDocumentsProvider.tree(place).toString(), "part 1.pdf", "application/pdf") }

    @Test
    fun aFileIsMadeWrittenAndDeletedWhileOneOfItsNameStays() = runBlocking<Unit> {
        File(folder, "part 1.pdf").writeText("theirs")
        val made = create()
        assertThat(folder.list()).asList().containsExactly("part 1.pdf", "part 1.pdf (1)")

        val saved = files.newSaveFile().apply { writeText("ours") }
        val _ = files.copy(saved, made)
        files.remove(saved)
        assertThat(File(folder, "part 1.pdf (1)").readText()).isEqualTo("ours")

        folders.discard(made)
        assertThat(folder.list()).asList().containsExactly("part 1.pdf")
        assertThat(File(folder, "part 1.pdf").readText()).isEqualTo("theirs")
        // Gone already: nothing to say.
        folders.discard(made)
    }

    @Test
    fun aFolderThatTakesNothingFailsAsReadingAndWritingDo() {
        for (place in listOf(FolderDocumentsProvider.REFUSING, FolderDocumentsProvider.FAULTY)) {
            assertThrows(IOException::class.java) { create(place) }
        }
        assertThat(folder.list()).isEmpty()
    }
}
