// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.net.Uri
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * A PDF the reader chose for its pages, opened with [engine] from [sources]: its file is [read], then it is [open]ed, on
 * [work]. Close it only once neither is running.
 */
class PickedPdf(private val engine: DocumentEngine, private val sources: DocumentSources, private val work: CoroutineDispatcher) :
    AutoCloseable {
    // Both are put here where they are opened, as what is returned from there is lost if the reader gave up meanwhile.
    @Volatile
    private var source: DocumentSource? = null

    @Volatile
    var session: DocumentSession? = null
        private set

    /** What its provider calls it; empty until it is [read]. */
    val name: String get() = source?.name.orEmpty()

    /** Reads the file at [uri]; throws [IOException] or [SecurityException] if it cannot be read. */
    suspend fun read(uri: Uri) = withContext(work) { source = sources.open(uri) }

    /**
     * Opens it, with [password] if it needs one, and returns whether it did: false if it needs another password. Throws
     * [DocumentDamagedException] if it is no PDF or cannot be read as one, [EngineDiedException] or [IOException].
     */
    suspend fun open(password: DocumentPassword?): Boolean {
        val file = checkNotNull(source) { "Nothing was read" }
        val failure = withContext(work) {
            when (val result = engine.open(file, password)) {
                is OpenResult.Opened -> null.also { session = result.session }
                OpenResult.PasswordRequired, OpenResult.IncorrectPassword -> null
                is OpenResult.Failed -> when (result.reason) {
                    OpenFailure.Unreadable -> DocumentDamagedException(null)
                    OpenFailure.ReadError -> IOException("The document cannot be read")
                    OpenFailure.EngineDied -> EngineDiedException(null)
                }
            }
        }
        if (failure != null) throw failure
        val opened = session ?: return false
        // Documents of other kinds open too, but have no pages to give.
        if (opened.info.version == null) throw DocumentDamagedException(null)
        return true
    }

    override fun close() {
        session?.close()
        source?.close()
    }
}
