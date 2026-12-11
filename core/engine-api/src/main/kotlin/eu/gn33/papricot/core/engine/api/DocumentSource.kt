// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/**
 * Random-access bytes of a document, for example a file opened through the Storage Access Framework.
 *
 * Engines read lazily while a session is open, so the source must stay open until every session opened from it is
 * closed. [read] may be called from several threads at once, so implementations must use positional reads.
 */
interface DocumentSource : AutoCloseable {
    /** Name for messages and logs, such as the file's display name. Never used to detect the format. */
    val name: String

    /** Total size in bytes. */
    val size: Long

    /**
     * Reads up to [length] bytes starting at [position] into [buffer] at [offset].
     * Returns the number of bytes read, or -1 if [position] is at or after the end.
     * Throws [java.io.IOException] if reading fails.
     */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

/** A [DocumentSource] over bytes in memory. */
class ByteArraySource(override val name: String, private val bytes: ByteArray) : DocumentSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        require(position >= 0) { "Negative position: $position" }
        require(offset >= 0 && length >= 0 && length <= buffer.size - offset) { "Range outside the buffer" }
        if (position >= bytes.size) return -1
        val count = minOf(length.toLong(), bytes.size - position).toInt()
        bytes.copyInto(buffer, destinationOffset = offset, startIndex = position.toInt(), endIndex = position.toInt() + count)
        return count
    }

    override fun close() = Unit

    override fun toString(): String = "ByteArraySource($name, $size bytes)"
}
