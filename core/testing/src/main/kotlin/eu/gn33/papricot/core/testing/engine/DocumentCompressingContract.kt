// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * How every [DocumentEngine] makes documents smaller (docs/adr/0076-compressing.md), checked against `compressing.pdf`
 * ([CompressingDocument]) and the protected copy of `smoke.pdf`. Subclass it once per engine, like [DocumentSavingContract].
 */
@Suppress("TooManyFunctions")
abstract class DocumentCompressingContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    protected abstract fun compressingSource(): DocumentSource

    protected abstract fun protectedSmokeSource(): DocumentSource

    /** A private directory for the files written; emptied after each test. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }
    private val closeables = mutableListOf<AutoCloseable>()
    private val files = mutableListOf<File>()

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        files.forEach { it.delete() }
        verifyAfterTest()
    }

    private fun newFile(): File = File.createTempFile("compressed-", ".pdf", scratchDirectory()).also(files::add)

    private fun writable(path: File): FileDescriptorFile {
        val access = RandomAccessFile(path, "rw")
        return FileDescriptorFile(path.name, access.fd, access)
    }

    protected suspend fun document(): DocumentSession = kept(engine.openOrFail(kept(compressingSource())))

    protected suspend fun compression(session: DocumentSession): Compression =
        kept(session.startCompressing(kept(writable(newFile()))))

    /** Writes the document at [level] and returns the file, whose size is what the engine says it is. */
    protected suspend fun write(compression: Compression, level: CompressionLevel): File {
        val path = newFile()
        val size = writable(path).use { compression.write(level, it) }
        assertThat(size).isEqualTo(path.length())
        return path
    }

    protected suspend fun open(path: File, password: String? = null): OpenResult {
        val access = RandomAccessFile(path, "r")
        val source = kept(FileDescriptorSource(path.name, access.fd, access))
        val result = engine.open(source, password?.let(::DocumentPassword))
        if (result is OpenResult.Opened) kept(result.session)
        return result
    }

    protected suspend fun opened(path: File, password: String? = null): DocumentSession {
        val result = open(path, password)
        return (result as OpenResult.Opened).session
    }

    @Test
    fun theLowerTheLevelTheSmallerTheFile() = runTest {
        val session = document()
        val sizes = CompressionLevel.entries.map { write(compression(session), it).length() }
        assertThat(sizes).isInStrictOrder(reverseOrder<Long>())
    }

    @Test
    fun theEstimateIsCloseToTheSize() = runTest {
        val compression = compression(document())
        for (level in CompressionLevel.entries) {
            val size = write(compression(document()), level).length()
            assertWithMessage("the estimate for $level, whose file has $size bytes").that(compression.estimate(level).toDouble())
                .isWithin(size * MARGIN).of(size.toDouble())
        }
    }

    @Test
    fun textStaysTextAtEveryLevel() = runTest {
        val session = document()
        for (level in CompressionLevel.entries) {
            val written = opened(write(compression(session), level))
            assertThat(written.info.pageCount).isEqualTo(CompressingDocument.PAGE_COUNT)
            assertThat(written.text(PageIndex(0))).isEqualTo(session.text(PageIndex(0)))
        }
    }

    @Test
    fun editsAreInTheSmallerFile() = runTest {
        val session = document()
        val square = AnnotationContent(AnnotationKind.Square, Rect(100f, 600f, 200f, 700f))
        session.edit(DocumentEdit.AddAnnotation(PageIndex(1), square))
        val compression = compression(session)
        // The session goes its own way from here on.
        session.undo()
        val written = opened(write(compression, CompressionLevel.Lossless))
        assertThat(written.annotations(PageIndex(1)).map { it.content.kind }).containsExactly(AnnotationKind.Square)
        assertThat(session.annotations(PageIndex(1))).isEmpty()
    }

    @Test
    fun aProtectedDocumentStaysProtected() = runTest {
        val source = kept(protectedSmokeSource())
        val session = kept((engine.open(source, DocumentPassword(SmokeDocument.PASSWORD)) as OpenResult.Opened).session)
        val path = write(compression(session), CompressionLevel.Balanced)
        assertThat(open(path)).isEqualTo(OpenResult.PasswordRequired)
        val written = opened(path, SmokeDocument.PASSWORD)
        assertThat(written.info.security).isEqualTo(session.info.security)
        assertThat(written.text(PageIndex(0))).isEqualTo(session.text(PageIndex(0)))
    }

    @Test
    fun theSessionMayCloseFirst() = runTest {
        val session = engine.openOrFail(kept(compressingSource()))
        val compression = compression(session)
        session.close()
        assertThat(compression.estimate(CompressionLevel.Lossless)).isGreaterThan(0)
        assertThat(opened(write(compression, CompressionLevel.Smallest)).info.pageCount).isEqualTo(CompressingDocument.PAGE_COUNT)
    }

    @Test
    fun aCancelledCallLeavesItUsable() = runTest {
        val compression = compression(document())
        val stopped = runCatching {
            coroutineScope {
                cancel()
                compression.estimate(CompressionLevel.Smallest)
            }
        }
        assertThat(stopped.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        assertThat(compression.estimate(CompressionLevel.Smallest)).isGreaterThan(0)
    }

    @Test
    fun itWritesOnce() = runTest {
        val compression = compression(document())
        val _ = write(compression, CompressionLevel.Balanced)
        val again = runCatching { writable(newFile()).use { compression.write(CompressionLevel.Balanced, it) } }
        assertThat(again.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun nothingWorksOnceItIsClosed() = runTest {
        val compression = compression(document())
        compression.close()
        compression.close()
        val estimated = runCatching { compression.estimate(CompressionLevel.Lossless) }
        assertThat(estimated.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
        val written = runCatching { writable(newFile()).use { compression.write(CompressionLevel.Lossless, it) } }
        assertThat(written.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
    }

    private companion object {
        /** How far the estimate may be from the size, as a share of it. */
        const val MARGIN = 0.1
    }
}
