// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import java.io.FileNotFoundException

/**
 * Hands the benchmark documents to the app as `content://` URIs backed by real files, the way file managers do.
 * Read-only; the app gets access through a URI permission grant ([documentUri]).
 */
class BenchmarkDocumentsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = PDF_MIME_TYPE

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Benchmark documents are read-only")
        val document = documentOf(uri)
        return ParcelFileDescriptor.open(document.file(requireNotNull(context)), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val document = documentOf(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val file = document.file(requireNotNull(context))
        return MatrixCursor(columns, 1).apply {
            addRow(
                columns.map { column ->
                    when (column) {
                        OpenableColumns.DISPLAY_NAME -> document.fileName
                        OpenableColumns.SIZE -> file.length()
                        else -> null
                    }
                },
            )
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read-only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int =
        throw UnsupportedOperationException("Read-only")

    override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = throw UnsupportedOperationException("Read-only")

    private fun documentOf(uri: Uri): BenchmarkDocument =
        uri.lastPathSegment?.let(BenchmarkDocument::byFileName) ?: throw FileNotFoundException("No benchmark document at $uri")

    companion object {
        const val AUTHORITY = "eu.gn33.papricot.benchmark.startup.documents"
        const val PDF_MIME_TYPE = "application/pdf"

        /**
         * The URI of [document]. The app remembers the place in a document by its URI (docs/adr/0018-remembered-place.md),
         * so another [copy] is a document it has never seen, which opens at page 1.
         */
        fun documentUri(document: BenchmarkDocument, copy: String): Uri = Uri.Builder()
            .scheme("content")
            .authority(AUTHORITY)
            .appendPath(document.fileName)
            .appendQueryParameter("copy", copy)
            .build()
    }
}
