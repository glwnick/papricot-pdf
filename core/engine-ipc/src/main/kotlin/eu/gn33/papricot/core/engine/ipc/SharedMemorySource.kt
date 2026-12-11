// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.SharedMemory
import eu.gn33.papricot.core.engine.api.DocumentSource
import java.nio.Buffer
import java.nio.ByteBuffer

/** Engine side: a document the app copied into shared memory, mapped read-only. Takes ownership of [memory]. */
internal class SharedMemorySource(private val memory: SharedMemory) : DocumentSource {
    private val mapping: ByteBuffer = memory.mapReadOnly()

    override val name: String = "shared memory"

    override val size: Long = mapping.capacity().toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        require(position >= 0) { "Negative position: $position" }
        require(offset >= 0 && length >= 0 && length <= buffer.size - offset) { "Range outside the buffer" }
        if (position >= size) return -1
        val count = minOf(length.toLong(), size - position).toInt()
        // A view per read keeps concurrent reads independent. The Buffer cast avoids ByteBuffer.position(int),
        // which only exists from API 34.
        val view = mapping.duplicate()
        val viewAsBuffer: Buffer = view
        viewAsBuffer.position(position.toInt())
        view.get(buffer, offset, count)
        return count
    }

    override fun close() {
        SharedMemory.unmap(mapping)
        memory.close()
    }
}
