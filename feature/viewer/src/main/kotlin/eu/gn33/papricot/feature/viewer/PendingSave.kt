// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.storage.DocumentFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/**
 * The document saved into private storage on its way to the reader's file (docs/adr/0036-saving.md), which the [session]
 * reads from once written: [files] makes it, working on [work], and removes its name once it is no longer needed.
 */
internal class PendingSave(
    private val session: DocumentSession,
    private val files: DocumentFiles,
    private val work: CoroutineDispatcher,
) {
    /** The last one written that did not reach the reader's file yet, or null. */
    var file: File? = null
        private set

    /**
     * Writes the document with every change into a new [file], replacing the one before; returns what the engine says of
     * it, or null if it did not write it. Throws
     * [EngineDiedException][eu.gn33.papricot.core.engine.api.EngineDiedException] if the engine stopped. Whatever stops it,
     * a file not written is closed and removed, so nothing is left behind.
     */
    suspend fun write(): SaveReport? {
        val made = withContext(work) { files.newSaveFile() }
        var target: FileDescriptorFile? = null
        var written: SaveReport? = null
        try {
            val access = withContext(work) { RandomAccessFile(made, "rw") }
            target = FileDescriptorFile(made.name, access.fd, access)
            written = try {
                session.save(target)
            } catch (expected: DocumentDamagedException) {
                null
            } catch (expected: IllegalStateException) {
                // Not a document the engine saves.
                null
            }
        } finally {
            if (written == null) {
                target?.close()
                files.remove(made)
            }
        }
        // The session reads the document from the new file now, which has every change, and closes it itself.
        if (written != null) {
            drop()
            file = made
        }
        return written
    }

    /** [file] is no longer needed: it reached the reader's file, or its changes went. */
    fun drop() {
        file?.let(files::remove)
        file = null
    }
}
