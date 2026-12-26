// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.RemoteException
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.NewDocument
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** App side of one PDF being made of others in the engine process (docs/adr/0070-merging.md). */
internal class RemoteNewDocument(private val remote: IEngineNewDocument) : NewDocument {
    private val nextRequestId = AtomicLong()
    private val closed = AtomicBoolean(false)

    override suspend fun add(source: DocumentSession, title: String?) {
        require(source is RemoteSession) { "A document of another engine" }
        val id = nextRequestId.incrementAndGet()
        call(onCancel = { remote.cancel(id) }) { remote.add(id, source.remote, title) }
    }

    override suspend fun finish() = call(onCancel = null) { remote.finish() }

    private suspend fun call(onCancel: (() -> Unit)?, block: () -> Int) {
        check(!closed.get()) { "The new document is closed" }
        val error = try {
            binderCall(onCancel, block)
        } catch (e: RemoteException) {
            throw EngineDiedException(e)
        }
        check(error)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            remote.close()
        } catch (expected: RemoteException) {
            // The engine is gone, and what it had with it.
        }
    }

    internal companion object {
        /** Throws what the EngineProtocol [error] code says of a file being written. */
        fun check(error: Int) {
            if (error == EngineProtocol.OK) return
            throw when (error) {
                EngineProtocol.ERROR_CANCELLED -> CancellationException("The engine aborted the call")
                EngineProtocol.ERROR_NOT_WRITTEN -> IOException("The new document cannot be written")
                else -> DocumentDamagedException(null)
            }
        }
    }
}
