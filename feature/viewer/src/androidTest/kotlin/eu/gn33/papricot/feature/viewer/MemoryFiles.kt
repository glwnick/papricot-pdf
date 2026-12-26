// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.OriginalChangedException
import eu.gn33.papricot.core.storage.UnreadablePictureException
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.IOException

/** What changing a document of [files] needs, but for other documents and pictures, of which there are none. */
internal fun toolsOf(files: DocumentFiles) = DocumentTools(
    FakeDocumentEngine(),
    DocumentSources { throw IOException("No $it") },
    files,
    { _, _, _, _ -> throw UnreadablePictureException(0) },
    Dispatchers.IO,
)

/** Documents held in memory, with saves in [directory]; writes fail while [failWrites]. */
internal class MemoryFiles(val directory: File) : DocumentFiles {
    val documents = mutableMapOf<String, ByteArray>()
    var failWrites = false
    var readOnly = false

    override suspend fun canWrite(uri: String): Boolean = !readOnly

    override suspend fun nameOf(uri: String): String? = uri.substringAfterLast('/')

    override suspend fun fingerprint(uri: String): FileFingerprint {
        val bytes = documents[uri] ?: throw IOException("No $uri")
        return FileFingerprint(bytes.size.toLong(), null, bytes.contentHashCode().toString())
    }

    override fun newSaveFile(): File = File.createTempFile("saved-", ".pdf", directory.apply { mkdirs() })

    override fun remove(saved: File) {
        saved.delete()
    }

    override suspend fun replace(uri: String, saved: File, expected: FileFingerprint): FileFingerprint {
        if (fingerprint(uri) != expected) throw OriginalChangedException()
        return copy(saved, uri)
    }

    override suspend fun copy(saved: File, uri: String): FileFingerprint {
        if (failWrites) throw IOException("The provider failed")
        documents[uri] = saved.readBytes()
        return fingerprint(uri)
    }
}
