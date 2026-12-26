// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class ContentDocumentSourcesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scratch = File(context.cacheDir, "sources-test").apply {
        deleteRecursively()
        mkdirs()
    }
    private val content = ByteArray(200_000) { (it * 31 % 256).toByte() }

    private fun DocumentSource.readAll(): ByteArray {
        val bytes = ByteArray(size.toInt())
        var position = 0
        while (position < bytes.size) position += read(position.toLong(), bytes, position, bytes.size - position)
        return bytes
    }

    private fun whole(descriptor: ParcelFileDescriptor) = AssetFileDescriptor(descriptor, 0, AssetFileDescriptor.UNKNOWN_LENGTH)

    @Test
    fun regularFileIsUsedDirectlyWithoutCopy() {
        val file = File(scratch, "doc.pdf").apply { writeBytes(content) }
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        ContentDocumentSources.sourceOf("doc.pdf", whole(descriptor), scratch).use { source ->
            assertThat(source).isInstanceOf(FileDescriptorSource::class.java)
            assertThat(source.name).isEqualTo("doc.pdf")
            assertThat(source.readAll()).isEqualTo(content)
            assertThat(scratch.list()).asList().containsExactly("doc.pdf")
        }
    }

    @Test
    fun pipeIsCopiedAndTheCopyLeavesNoFileBehind() {
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        val writer = thread { ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(content) } }
        val source = ContentDocumentSources.sourceOf("streamed.pdf", whole(readEnd), scratch)
        writer.join()
        source.use {
            assertThat(it.size).isEqualTo(content.size.toLong())
            assertThat(it.readAll()).isEqualTo(content)
            assertThat(scratch.list()).isEmpty()
        }
    }

    @Test
    fun providersMayStreamStateALengthOrServePartOfAFile() = runTest {
        for (path in listOf(OddDocumentsProvider.STREAM, OddDocumentsProvider.WHOLE, OddDocumentsProvider.PART)) {
            ContentDocumentSources(context).open(OddDocumentsProvider.uri(path)).use { source ->
                assertWithMessage("name of $path").that(source.name).isEqualTo(path)
                assertWithMessage("size of $path").that(source.size).isEqualTo(OddDocumentsProvider.CONTENT.size.toLong())
                assertWithMessage("content of $path").that(source.readAll().contentEquals(OddDocumentsProvider.CONTENT)).isTrue()
            }
        }
    }

    /** Android may stop the app in the middle of a long copy, so no part of a document may have a name meanwhile. */
    @Test
    fun aCopyUnderWayHasNoNameOnDisk() = runBlocking {
        val before = context.cacheDir.list().orEmpty().toSet()
        val opening = openStalled()
        try {
            waitUntilCopied()
            assertThat(context.cacheDir.list().orEmpty().toSet() - before).isEmpty()
        } finally {
            OddDocumentsProvider.stalledPipe?.close()
            opening.join()
        }
    }

    /** The user leaves a document that another app streams slowly, or without end. */
    @Test
    fun leavingStopsTheCopyAtOnce() = runBlocking {
        val opening = openStalled()
        try {
            waitUntilCopied()
            val stopped = withTimeoutOrNull(LEAVE_TIMEOUT_MS) { opening.cancelAndJoin() }
            assertWithMessage("The copy stopped").that(stopped).isNotNull()
        } finally {
            OddDocumentsProvider.stalledPipe?.close()
            opening.join()
        }
    }

    /** Starts opening a document that stops coming halfway. */
    private fun CoroutineScope.openStalled(): Job {
        OddDocumentsProvider.stalledPipe = null
        val uri = OddDocumentsProvider.uri(OddDocumentsProvider.STALLED)
        return launch(Dispatchers.IO) { ContentDocumentSources(context).open(uri).close() }
    }

    /** Waits until the provider's pipe was read empty: everything sent so far is copied. */
    private suspend fun waitUntilCopied() {
        while (OddDocumentsProvider.stalledPipe == null) delay(POLL_MS)
        delay(COPY_MS)
    }

    /** The viewer says that a file cannot be read; any other exception would stop the app. */
    @Test
    fun aProviderThatThrowsIsAReadError() = runTest {
        val error = runCatching { ContentDocumentSources(context).open(OddDocumentsProvider.uri(OddDocumentsProvider.GONE)).close() }
        assertThat(error.exceptionOrNull()).isInstanceOf(IOException::class.java)
        val availability = ContentDocumentAvailability(context.contentResolver)
        assertThat(availability.accessTo(OddDocumentsProvider.uri(OddDocumentsProvider.GONE).toString())).isEqualTo(DocumentAccess.Gone)
    }

    private companion object {
        const val POLL_MS = 10L

        /** Far more than copying 200 KB takes. */
        const val COPY_MS = 500L
        const val LEAVE_TIMEOUT_MS = 2_000L
    }
}
