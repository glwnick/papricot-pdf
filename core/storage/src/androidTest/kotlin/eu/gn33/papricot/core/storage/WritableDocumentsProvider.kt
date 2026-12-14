// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import kotlin.concurrent.thread

/**
 * Serves files of its own [directory] that can be read and written, as a file manager's provider does: [FILE] as the
 * file itself, [FAILING] through a pipe that takes [FAIL_AFTER] bytes of a write and then breaks, as a provider
 * that loses its connection half way does, and [READ_ONLY] only for reading, refusing to open it for a write. It names
 * each document and tells when it last changed.
 */
class WritableDocumentsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = fileOf(uri)
        val writing = mode.contains('w')
        if (writing && uri.pathSegments.first() == READ_ONLY) throw FileNotFoundException("Read only: $uri")
        return if (writing && uri.pathSegments.first() == FAILING) {
            brokenPipeInto(
                file
            )
        } else {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        }
    }

    /** A pipe whose reader writes the first [FAIL_AFTER] bytes into [file], as "rwt" would, then stops reading. */
    private fun brokenPipeInto(file: File): ParcelFileDescriptor {
        val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
        thread {
            ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                FileOutputStream(file).use { output ->
                    val bytes = ByteArray(FAIL_AFTER)
                    var read = 0
                    while (read < FAIL_AFTER) {
                        val count = input.read(bytes, read, FAIL_AFTER - read)
                        if (count < 0) break
                        read += count
                    }
                    output.write(bytes, 0, read)
                }
            }
        }
        return writeEnd
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val file = fileOf(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME)
        return MatrixCursor(columns).apply {
            addRow(
                columns.map { column ->
                    when (column) {
                        OpenableColumns.DISPLAY_NAME -> file.name
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                        else -> null
                    }
                },
            )
        }
    }

    override fun getType(uri: Uri): String = "application/pdf"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0

    private fun fileOf(uri: Uri): File = File(directory(checkNotNull(context)), uri.lastPathSegment ?: error("No document"))

    companion object {
        const val FILE = "file"
        const val FAILING = "failing"
        const val READ_ONLY = "read-only"

        /** How much of a write a [FAILING] document takes before its pipe breaks. */
        const val FAIL_AFTER = 10_000

        fun directory(context: android.content.Context): File = File(context.cacheDir, "writable-documents").apply { mkdirs() }

        fun uri(kind: String, name: String): Uri = Uri.parse("content://eu.gn33.papricot.core.storage.test.writable/$kind/$name")
    }
}
