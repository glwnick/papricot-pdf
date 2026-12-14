// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/** Writing saved documents into providers' files, and refusing to when that could lose anything (docs/adr/0036-saving.md). */
@RunWith(AndroidJUnit4::class)
class ContentDocumentFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = ContentDocumentFiles(context)
    private val directory = WritableDocumentsProvider.directory(context)
    private val made = mutableListOf<File>()

    @After
    fun removeFiles() {
        made.forEach { it.delete() }
        directory.listFiles()?.forEach { it.delete() }
    }

    private fun original(name: String, bytes: ByteArray): File = File(directory, name).apply { writeBytes(bytes) }

    private fun saved(bytes: ByteArray): File = files.newSaveFile().apply { writeBytes(bytes) }.also(made::add)

    @Test
    fun aSaveReplacesTheFileWithTheSavedOneAndKnowsItAfter() = runTest {
        val file = original("report.pdf", ORIGINAL)
        val uri = WritableDocumentsProvider.uri(WritableDocumentsProvider.FILE, file.name).toString()
        val before = files.fingerprint(uri)
        assertThat(before.size).isEqualTo(ORIGINAL.size.toLong())
        assertThat(files.canWrite(uri)).isTrue()

        val after = files.replace(uri, saved(SAVED), before)

        assertThat(file.readBytes()).isEqualTo(SAVED)
        assertThat(after).isEqualTo(files.fingerprint(uri))
        assertThat(after).isNotEqualTo(before)
    }

    @Test
    fun aFileAnotherAppChangedIsNotWritten() = runTest {
        val file = original("report.pdf", ORIGINAL)
        val uri = WritableDocumentsProvider.uri(WritableDocumentsProvider.FILE, file.name).toString()
        val opened = files.fingerprint(uri)
        // Another app changes the first bytes, keeping the size.
        val changed = ORIGINAL.copyOf().also { it[0] = (it[0] + 1).toByte() }
        file.writeBytes(changed)

        val saved = saved(SAVED)
        assertThrows(OriginalChangedException::class.java) { runBlocking { files.replace(uri, saved, opened) } }
        assertThat(file.readBytes()).isEqualTo(changed)
    }

    @Test
    fun aChangeAtTheEndOrInSizeIsNoticedToo() = runTest {
        val file = original("report.pdf", ORIGINAL)
        val uri = WritableDocumentsProvider.uri(WritableDocumentsProvider.FILE, file.name).toString()
        val opened = files.fingerprint(uri)
        file.writeBytes(ORIGINAL.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
        assertThat(files.fingerprint(uri)).isNotEqualTo(opened)
        file.writeBytes(ORIGINAL + byteArrayOf(1))
        assertThat(files.fingerprint(uri)).isNotEqualTo(opened)
    }

    @Test
    fun aProviderFailingHalfWayFailsTheSaveAndTheSavedFileIsKept() = runTest {
        val file = original("report.pdf", ORIGINAL)
        val uri = WritableDocumentsProvider.uri(WritableDocumentsProvider.FAILING, file.name).toString()
        val opened = files.fingerprint(uri)
        val saved = saved(SAVED)

        assertThrows(IOException::class.java) { runBlocking { files.replace(uri, saved, opened) } }

        assertThat(saved.readBytes()).isEqualTo(SAVED)
        assertThat(file.length()).isLessThan(SAVED.size.toLong())
    }

    @Test
    fun aProviderRefusingTheWriteFailsTheSaveBeforeTheFileChanges() = runTest {
        val file = original("report.pdf", ORIGINAL)
        val uri = WritableDocumentsProvider.uri(WritableDocumentsProvider.READ_ONLY, file.name).toString()
        val opened = files.fingerprint(uri)
        val saved = saved(SAVED)

        assertThrows(IOException::class.java) { runBlocking { files.replace(uri, saved, opened) } }

        assertThat(file.readBytes()).isEqualTo(ORIGINAL)
        assertThat(saved.readBytes()).isEqualTo(SAVED)
    }

    @Test
    fun aCopyIsWrittenIntoANewDocument() = runTest {
        val copy = original("copy.pdf", ByteArray(0))
        val uri = WritableDocumentsProvider.uri(WritableDocumentsProvider.FILE, copy.name).toString()
        val written = files.copy(saved(SAVED), uri)
        assertThat(copy.readBytes()).isEqualTo(SAVED)
        assertThat(written.size).isEqualTo(SAVED.size.toLong())
        assertThat(files.nameOf(uri)).isEqualTo("copy.pdf")
    }

    @Test
    fun aStreamedDocumentHasTheFingerprintOfTheSameFile() = runTest {
        val streamed = files.fingerprint(OddDocumentsProvider.uri(OddDocumentsProvider.STREAM).toString())
        val whole = files.fingerprint(OddDocumentsProvider.uri(OddDocumentsProvider.WHOLE).toString())
        assertThat(streamed).isEqualTo(whole)
        assertThat(whole.size).isEqualTo(OddDocumentsProvider.CONTENT.size.toLong())
    }

    @Test
    fun saveFilesArePrivateAndGoWhenRemoved() {
        val saved = files.newSaveFile()
        assertThat(saved.canonicalPath).startsWith(context.noBackupFilesDir.canonicalPath)
        files.remove(saved)
        assertThat(saved.exists()).isFalse()
    }

    private companion object {
        /** Larger than two fingerprint edges, so the middle is read by neither. */
        val ORIGINAL = ByteArray(300_000) { (it * 7 % 251).toByte() }
        val SAVED = ByteArray(310_000) { (it * 13 % 241).toByte() }
    }
}
