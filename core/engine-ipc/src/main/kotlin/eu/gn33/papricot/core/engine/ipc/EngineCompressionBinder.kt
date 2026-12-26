// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.FileDescriptorFile

/**
 * Engine side of one [compression] (docs/adr/0076-compressing.md), which works in the file [work]. Closes both when the app
 * closes it. Failures reach the app as [EngineCalls] tells them.
 */
internal class EngineCompressionBinder(private val compression: Compression, private val work: AutoCloseable) : IEngineCompression.Stub() {
    private val calls = EngineCalls()

    override fun estimate(requestId: Long, level: Int, size: LongArray): Int =
        calls.run(requestId) { size[0] = compression.estimate(levelOf(level)) }

    override fun write(requestId: Long, level: Int, target: ParcelFileDescriptor, size: LongArray): Int =
        FileDescriptorFile("compressed", target.fileDescriptor, target).use { file ->
            calls.run(requestId) { size[0] = compression.write(levelOf(level), file) }
        }

    private fun levelOf(ordinal: Int) = requireNotNull(CompressionLevel.entries.getOrNull(ordinal)) { "Unknown level: $ordinal" }

    override fun cancel(requestId: Long) = calls.cancel(requestId)

    override fun close() {
        compression.close()
        work.close()
    }
}
