// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.storage.DocumentFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Prints the document of [session] (docs/adr/0028-print.md), as [name]: its [original] file, if it has one a printer can take
 * and still is it ([isOriginal], not once it is edited: docs/adr/0036-saving.md), a copy made for the printer, kept in private
 * [files], or its pages, rendered and encoded by [encoder].
 */
internal class DocumentPrints(
    private val name: String,
    private val session: DocumentSession,
    private val original: PrintableFile?,
    private val files: PrintFiles,
    private val encoder: StripEncoder,
    private val isOriginal: () -> Boolean = { true },
) {
    /** Whether there are annotations, which the reader may leave out; not if that cannot be told. */
    suspend fun hasAnnotations(): Boolean = session.info.version != null && try {
        session.hiddenData().let { found -> ANNOTATIONS.any { (found[it] ?: 0) > 0 } }
    } catch (expected: EngineException) {
        false
    }

    /** A print job, with the document's annotations or without. */
    fun job(annotations: Boolean = true): DocumentPrint {
        val source = PrintSource(PrintCopy(session, files, annotations)) { if (annotations) fileToSend() else null }
        return DocumentPrint(name, session, source, encoder)
    }

    /** The original file, if a printer prints it as it is shown: nothing is over its pages, which other readers may leave out. */
    private suspend fun fileToSend(): PrintableFile? {
        val file = original?.takeIf { isOriginal() } ?: return null
        return try {
            file.takeIf { !session.hasMoreThanPages() }
        } catch (expected: EngineException) {
            // The copy, or the rendered pages, will say what is wrong with it.
            null
        }
    }

    private companion object {
        val ANNOTATIONS = listOf(HiddenData.Comments, HiddenData.Attachments)
    }
}

/** Private [files] for copies made for a printer, which are read and written on [work]. */
internal class PrintFiles(val files: DocumentFiles, val work: CoroutineDispatcher)

/** What a print job sends, found when it is first asked for: the file [original] gives, if any, else a [copy]. */
internal class PrintSource(private val copy: PrintCopy, private val original: suspend () -> PrintableFile?) {
    private var found: PrintableFile? = null
    private val turns = Mutex()

    /** Whether it was found that a file is sent, which is the same on any paper. */
    val isFile: Boolean get() = found != null

    /**
     * The file to send; null if the pages have to be rendered. Throws [PrintFailure.AnnotationsKept] if they were not to show
     * the annotations. What is on its way is finished even if the caller is cancelled, as the print dialog asks again.
     */
    suspend fun file(): PrintableFile? = withContext(NonCancellable) {
        turns.withLock { found ?: (original() ?: copy.make()).also { found = it } }
    }

    /** The print job is over. */
    fun close() = copy.close()
}

/** The document of [session] written for a printer, with its [annotations] or without, into one of [place]. */
internal class PrintCopy(private val session: DocumentSession, private val place: PrintFiles, private val annotations: Boolean) {
    private var made: CopiedFile? = null
    private var isClosed = false

    /** Makes it; null if it cannot be made, and the pages are to be rendered instead with what is over them. */
    suspend fun make(): PrintableFile? {
        val copy = if (session.info.version == null) null else write()
        if (copy == null && !annotations) throw PrintFailure.AnnotationsKept()
        return copy?.also(::keep)
    }

    private suspend fun write(): CopiedFile? = try {
        var written: File? = null
        val work = place.files.written(place.work) { work ->
            written = place.files.written(place.work) { session.writeForPrint(work, it, annotations) }
        }
        place.files.remove(work)
        written?.let { withContext(place.work) { CopiedFile(it) } }
    } catch (expected: EngineException) {
        null
    } catch (expected: IOException) {
        null
    } catch (expected: IllegalStateException) {
        // The document was closed meanwhile, which rendering its pages says.
        null
    }

    private fun keep(copy: CopiedFile) = synchronized(this) { if (isClosed) remove(copy) else made = copy }

    fun close() = synchronized(this) {
        isClosed = true
        made?.let(::remove)
        made = null
    }

    private fun remove(copy: CopiedFile) {
        copy.close()
        place.files.remove(copy.file)
    }

    private class CopiedFile(val file: File) : PrintableFile, AutoCloseable {
        private val access = RandomAccessFile(file, "r")

        override fun read(position: Long, buffer: ByteArray): Int = synchronized(access) {
            access.seek(position)
            access.read(buffer)
        }

        override fun close() = access.close()
    }
}
