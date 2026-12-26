// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.os.RemoteException
import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** App side of a document being made smaller in the engine process (docs/adr/0076-compressing.md). */
internal class RemoteCompression(private val remote: IEngineCompression) : Compression {
    private val nextRequestId = AtomicLong()
    private val closed = AtomicBoolean(false)

    override suspend fun estimate(level: CompressionLevel): Long = call { id, size -> remote.estimate(id, level.ordinal, size) }

    /** The engine writes through its own copy of the file's descriptor. */
    override suspend fun write(level: CompressionLevel, target: WritableDocumentFile): Long {
        require(target is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        return call { id, size ->
            ParcelFileDescriptor.dup(target.fileDescriptor).use { remote.write(id, level.ordinal, it, size) }
        }
    }

    private suspend fun call(block: (id: Long, size: LongArray) -> Int): Long {
        check(!closed.get()) { "The compression is closed" }
        val id = nextRequestId.incrementAndGet()
        val size = LongArray(1)
        val error = try {
            binderCall(onCancel = { remote.cancel(id) }) { block(id, size) }
        } catch (e: RemoteException) {
            throw EngineDiedException(e)
        }
        RemoteNewDocument.check(error)
        return size[0]
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            remote.close()
        } catch (expected: RemoteException) {
            // The engine is gone, and what it had with it.
        }
    }
}
