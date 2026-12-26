// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Writes new files for the reader whole or not at all (docs/adr/0069-extracting-and-splitting.md): each is made in private
 * storage, and copied where it belongs only then. One that does not come to be, also because the caller was cancelled, leaves
 * no empty file behind.
 */
class WholeFiles(private val files: DocumentFiles, private val folders: DocumentFolders) {
    /**
     * Has [make] write a file, and copies it into a new one in [folder], called [name] or, if that is taken, something like it.
     * Throws as [make], [DocumentFolders.create] and [DocumentFiles.copy] do.
     */
    suspend fun create(folder: String, name: String, mimeType: String, make: suspend (File) -> Unit) {
        // An address that got lost on its way here would leave an empty file.
        val target = withContext(NonCancellable) { folders.create(folder, name, mimeType) }
        write(target, mayGo = { true }, make)
    }

    /**
     * Has [make] write a file, and copies it into [target], which the reader just made, or chose to have written over: one that
     * holds something stays as it was until there is something to put in its place, and is never deleted. [refuse] throws for a
     * target, holding what it is given, that must not be written. Throws as [make] and [DocumentFiles.copy] do.
     */
    suspend fun fill(target: String, refuse: (FileFingerprint?) -> Unit = {}, make: suspend (File) -> Unit) = write(
        target,
        mayGo = {
            val before = withContext(NonCancellable) { files.fingerprintOrNull(target) }
            (before?.size == 0L).also { isEmpty -> if (!isEmpty) refuse(before) }
        },
        make,
    )

    private suspend fun write(target: String, mayGo: suspend () -> Boolean, make: suspend (File) -> Unit) {
        val isEmpty = mayGo()
        var isWhole = false
        var made: File? = null
        try {
            made = files.newSaveFile()
            make(made)
            val _ = files.copy(made, target)
            isWhole = true
        } finally {
            made?.let(files::remove)
            if (!isWhole && isEmpty) withContext(NonCancellable) { folders.discard(target) }
        }
    }
}
