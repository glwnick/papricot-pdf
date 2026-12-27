// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import android.system.ErrnoException
import android.util.Log
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import java.io.IOException
import java.nio.ByteBuffer

/** Hands documents to the engine's process: a file's descriptor, or the bytes of anything else in shared memory. */
internal object SourceTransfer {
    private const val TAG = "PapricotEngine"
    private const val COPY_CHUNK_BYTES = 64 * 1024

    /**
     * Hands [source] to [engine], as a [file] or in [memory]; null for an empty source, which no engine can read. Throws
     * [IOException] if it cannot be read, and [RemoteException] if the engine died.
     *
     * Binder sends a duplicate of the descriptor, which the engine keeps while it reads the document. SELinux may forbid the
     * isolated engine from receiving a descriptor with the file's label, and binder then reports the refused transfer
     * exactly like a dead process. If the engine still answers, the file is copied into shared memory instead.
     */
    fun <T : Any> send(source: DocumentSource, engine: IBinder, file: (ParcelFileDescriptor) -> T, memory: (SharedMemory) -> T): T? {
        if (source is FileDescriptorSource) {
            try {
                return ParcelFileDescriptor.dup(source.fileDescriptor).use(file)
            } catch (e: RemoteException) {
                if (!engine.pingBinder()) throw e
                Log.i(TAG, "The engine may not receive this file's descriptor; copying it instead")
            }
        }
        return if (source.size == 0L) null else copyToSharedMemory(source).use(memory)
    }

    /** Has the document [remote] make [edit]. A file that is empty or cannot be read is a damaged one. */
    fun insert(edit: DocumentEdit.InsertPages, remote: IEngineSession): EditReply = try {
        send(
            edit.file,
            remote.asBinder(),
            file = { remote.insertPages(it, null, edit.count, edit.before) },
            memory = { remote.insertPages(null, it, edit.count, edit.before) },
        )
    } catch (e: IOException) {
        throw DocumentDamagedException(null, e)
    } ?: throw DocumentDamagedException(null)

    /** Has the document [remote] know the font in [file] as [id], and returns its error code. A file that is empty holds none. */
    fun addFont(id: String, file: DocumentSource, remote: IEngineSession): Int =
        send(file, remote.asBinder(), file = { remote.addFont(id, it, null) }, memory = { remote.addFont(id, null, it) })
            ?: EngineProtocol.ERROR_NOT_WRITTEN

    /** The engine's end of [send]: what was sent, as a file or in memory, which the caller closes. */
    fun received(file: ParcelFileDescriptor?, memory: SharedMemory?): DocumentSource = when {
        file != null -> FileDescriptorSource("sent", file.fileDescriptor, file)
        else -> SharedMemorySource(requireNotNull(memory) { "Nothing was sent" })
    }

    /** Copies [source] into memory the engine can read; an [IOException] if there is not enough for it. */
    private fun copyToSharedMemory(source: DocumentSource): SharedMemory {
        if (source.size > Int.MAX_VALUE) throw IOException("${source.name} is too large to copy into memory")
        var memory: SharedMemory? = null
        var copied = false
        try {
            memory = SharedMemory.create("papricot-document", source.size.toInt())
            val mapping = memory.mapReadWrite()
            try {
                copyInto(source, mapping)
            } finally {
                SharedMemory.unmap(mapping)
            }
            copied = true
            return memory
        } catch (e: ErrnoException) {
            throw IOException("No memory to copy ${source.name} into", e)
        } finally {
            if (!copied) memory?.close()
        }
    }

    private fun copyInto(source: DocumentSource, target: ByteBuffer) {
        val chunk = ByteArray(COPY_CHUNK_BYTES)
        var position = 0L
        while (position < source.size) {
            val count = source.read(position, chunk, 0, minOf(chunk.size.toLong(), source.size - position).toInt())
            if (count <= 0) throw IOException("${source.name} ended early")
            target.put(chunk, 0, count)
            position += count
        }
    }
}
