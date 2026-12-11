// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.model.PageSize
import java.io.IOException

/**
 * The source and session of one document, from the moment opening starts. Opening runs off the main thread
 * (docs/adr/0010-startup.md) while the user may already have closed the document or opened another; [close] releases
 * whatever was opened so far, and anything opened after it is closed at once instead of kept. Thread-safe.
 */
internal class OpenResources {
    private var closed = false

    @get:Synchronized
    var source: DocumentSource? = null
        private set

    @get:Synchronized
    var session: DocumentSession? = null
        private set

    /** Keeps [source]; false, with [source] closed, if these resources are closed already. */
    @Synchronized
    fun adopt(source: DocumentSource): Boolean {
        if (closed) {
            source.close()
            return false
        }
        this.source = source
        return true
    }

    /** Keeps [session]; false, with [session] closed, if these resources are closed already. */
    @Synchronized
    fun adopt(session: DocumentSession): Boolean {
        if (closed) {
            session.close()
            return false
        }
        this.session = session
        return true
    }

    /**
     * Reads the source into [buffer] from [position], as [DocumentSource.read] does, while these resources are open:
     * once they are closed it throws [IOException], so it never reads a descriptor that may belong to another file by
     * then (docs/adr/0028-print.md). Closing waits for a read under way.
     */
    @Synchronized
    fun readSource(position: Long, buffer: ByteArray): Int {
        val open = source?.takeUnless { closed } ?: throw IOException("The document is closed")
        return open.read(position, buffer, 0, buffer.size)
    }

    /** Closes the session, then the source it reads. Idempotent. */
    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        session?.close()
        source?.close()
        session = null
        source = null
    }
}

/** What opening a document off the main thread came to. */
internal sealed interface OpenOutcome {
    /** Open, with the sizes of the first pages read; [fileSize] is the file's size in bytes. */
    class Ready(
        val name: String,
        val fileSize: Long,
        val session: DocumentSession,
        val place: ReadingPlace,
        val firstSizes: FirstSizes,
    ) : OpenOutcome

    data class NeedsPassword(val name: String, val wrongPassword: Boolean) : OpenOutcome

    data class Failed(val reason: ViewerUiState.Failed.Reason) : OpenOutcome

    /** The document was closed while it was being opened; nothing is left to show or release. */
    data object Abandoned : OpenOutcome
}

/** The sizes of the pages around the one a document opens at, from page [start]; null for a page too damaged to load. */
internal class FirstSizes(val start: Int, val sizes: List<PageSize?>)
