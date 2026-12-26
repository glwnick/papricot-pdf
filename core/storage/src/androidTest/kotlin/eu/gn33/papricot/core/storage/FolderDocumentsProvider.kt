// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Folders of files, as a file manager gives them to other apps: those in its own [directory]. A name that is taken gets a
 * number, as Android's own providers do; [REFUSING] takes no file, and [FAULTY] fails as a provider with a mistake does.
 */
class FolderDocumentsProvider : DocumentsProvider() {
    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(projection ?: emptyArray())

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor =
        MatrixCursor(projection ?: arrayOf(Document.COLUMN_DOCUMENT_ID)).apply { newRow().add(Document.COLUMN_DOCUMENT_ID, documentId) }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: emptyArray())

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = documentId.startsWith("$parentDocumentId/")

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (parentDocumentId == REFUSING) throw FileNotFoundException("Nothing goes in here")
        check(parentDocumentId != FAULTY) { "A mistake" }
        val names = sequenceOf(displayName) + generateSequence(1) { it + 1 }.map { "$displayName ($it)" }
        return names.map { "$parentDocumentId/$it" }.first { file(it).createNewFile() }
    }

    override fun deleteDocument(documentId: String) {
        if (!file(documentId).delete()) throw FileNotFoundException("No $documentId")
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))

    private fun file(id: String) = File(directory(checkNotNull(context)), id)

    companion object {
        const val FOLDER = "folder"
        const val REFUSING = "refusing"
        const val FAULTY = "faulty"

        fun directory(context: Context): File = File(context.cacheDir, "folder-documents")

        /** The folder [name] as the folder picker names it. */
        fun tree(name: String): Uri = DocumentsContract.buildTreeDocumentUri("eu.gn33.papricot.core.storage.test.folders", name)
    }
}
