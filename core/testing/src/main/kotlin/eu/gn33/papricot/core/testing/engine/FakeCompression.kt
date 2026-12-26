// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.Compression
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * What a fake engine makes of [document] when it compresses it (docs/adr/0076-compressing.md): a file as large as [sizeAt]
 * says, which throws once the engine died.
 */
internal class FakeCompression(
    private val document: FakeDocument,
    private val saved: FakeSavedDocuments,
    private val sizeAt: suspend (CompressionLevel) -> Long,
    private val onClosed: () -> Unit,
) : Compression {
    @Volatile
    private var isOpen = true

    @Volatile
    private var written = false

    override suspend fun estimate(level: CompressionLevel): Long {
        checkUsable()
        return sizeAt(level)
    }

    override suspend fun write(level: CompressionLevel, target: WritableDocumentFile): Long {
        checkUsable()
        written = true
        saved.write(document, target, sizeAt(level).toInt())
        return target.size
    }

    private suspend fun checkUsable() {
        currentCoroutineContext().ensureActive()
        check(isOpen && !written) { "The compression is closed or written" }
    }

    override fun close() {
        if (isOpen) onClosed()
        isOpen = false
    }

    companion object {
        /** Smaller the lower the level is, and never too small for the marker of a saved document. */
        fun sizeOf(level: CompressionLevel): Long = when (level) {
            CompressionLevel.Lossless -> 900
            CompressionLevel.Balanced -> 600
            CompressionLevel.Smallest -> 300
        }
    }
}
