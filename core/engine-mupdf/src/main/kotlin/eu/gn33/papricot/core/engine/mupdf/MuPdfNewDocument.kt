// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.NewDocument
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A PDF made of whole documents of a [MuPdfDocumentEngine] (docs/adr/0070-merging.md), written into [target] on
 * [dispatcher]. Its lock is only ever taken after a session's own.
 */
class MuPdfNewDocument internal constructor(private val target: WritableDocumentFile, private val dispatcher: CoroutineDispatcher) :
    NewDocument {
    private val file = PagesFile(target)

    /** Whether documents can still be added; not once one failed half way. */
    private var isOpen = true
    private var isClosed = false

    override suspend fun add(source: DocumentSession, title: String?) {
        require(source is MuPdfSession) { "A document of another engine" }
        source.read { document, stop ->
            step {
                val pages = List(source.pageCount) { it }
                file.add(document, pages, title, stop)
                isOpen = true
            }
        }
    }

    override suspend fun finish() = withContext(dispatcher) {
        step {
            check(file.pageCount > 0) { "No document was added" }
            file.finish()
            PagesFile.check(target, file.pageCount)
        }
    }

    /** Runs [block], after which this is over unless the block says otherwise. */
    private fun step(block: () -> Unit) = synchronized(file) {
        check(isOpen && !isClosed) { "The new document is finished, failed or closed" }
        isOpen = false
        block()
    }

    /** Waits for a document on its way in, which the caller has cancelled. */
    override fun close() = synchronized(file) {
        if (!isClosed) {
            isClosed = true
            file.close()
        }
    }
}

/** Runs [block], which writes what MuPDF reads: [IOException]s are of the file written, whatever else goes wrong is damage. */
internal inline fun <T> writing(block: () -> T): T = try {
    block()
} catch (e: IOException) {
    throw e
} catch (e: EngineException) {
    throw e
} catch (e: IllegalStateException) {
    throw e
} catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
    throw DocumentDamagedException(null, e)
}
