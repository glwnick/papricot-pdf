// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import android.provider.DocumentsContract
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * New files in folders the reader picked with Android's folder picker (docs/adr/0069-extracting-and-splitting.md). Files
 * and folders are named by their content URIs. Every call to a provider goes through [askProvider].
 */
interface DocumentFolders {
    /**
     * Makes an empty file called [name], of the type [mimeType], in [folder], and returns it. A file of that name is left as
     * it is, and the new one gets another name. Throws [IOException] or [SecurityException] if the folder takes none.
     */
    suspend fun create(folder: String, name: String, mimeType: String): String

    /**
     * Deletes [document], which [create] just made or was made for this app, as nothing whole came into it. It may stay if its
     * provider refuses.
     */
    suspend fun discard(document: String)

    companion object {
        /** No folder takes a file. */
        val None: DocumentFolders = object : DocumentFolders {
            override suspend fun create(folder: String, name: String, mimeType: String): String = throw IOException("No folders")

            override suspend fun discard(document: String) = Unit
        }
    }
}

/** [DocumentFolders] of the providers on this device. */
class ContentDocumentFolders(context: Context, private val io: CoroutineDispatcher = Dispatchers.IO) : DocumentFolders {
    private val resolver = context.applicationContext.contentResolver

    override suspend fun create(folder: String, name: String, mimeType: String): String = withContext(io) {
        val tree = folder.toUri()
        val made = askProvider {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            DocumentsContract.createDocument(resolver, parent, mimeType, name)
        }
        made?.toString() ?: throw IOException("$name cannot be made in $folder")
    }

    override suspend fun discard(document: String) = withContext(io) {
        try {
            val _ = askProvider { DocumentsContract.deleteDocument(resolver, document.toUri()) }
        } catch (expected: IOException) {
            // Whoever wrote it says that it is not whole.
        } catch (expected: SecurityException) {
            // As above.
        }
    }
}
