// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * A [DocumentSource] over a seekable file descriptor, such as one the Storage Access Framework returns.
 *
 * An engine in another process receives [fileDescriptor] itself, so no bytes are copied.
 * Reads are positional (`pread`), so concurrent reads are safe.
 * [owner] owns the descriptor and is closed by [close], for example the `ParcelFileDescriptor` it came from.
 */
open class FileDescriptorSource(
    final override val name: String,
    val fileDescriptor: FileDescriptor,
    private val owner: AutoCloseable,
) : DocumentSource {
    // A stream built from a descriptor does not own it, so dropping the stream or its channel never closes it.
    private val channel: FileChannel = FileInputStream(fileDescriptor).channel

    final override val size: Long = channel.size()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        require(position >= 0) { "Negative position: $position" }
        require(offset >= 0 && length >= 0 && length <= buffer.size - offset) { "Range outside the buffer" }
        if (length == 0) return 0
        if (position >= size) return -1
        val count = try {
            channel.read(ByteBuffer.wrap(buffer, offset, length), position)
        } catch (e: IOException) {
            throw IOException("Cannot read $name", e)
        }
        return if (count <= 0) -1 else count
    }

    override fun close() = owner.close()

    override fun toString(): String = "FileDescriptorSource($name, $size bytes)"
}
