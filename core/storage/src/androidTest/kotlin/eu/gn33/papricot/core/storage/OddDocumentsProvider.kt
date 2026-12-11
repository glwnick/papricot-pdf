// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import kotlin.concurrent.thread

/**
 * Serves [CONTENT] the ways providers of other apps do, one per path: [STREAM] through a pipe, [WHOLE] as a file whose
 * length it states, [PART] from the middle of a larger file, [STALLED] through a pipe that sends some of it and then neither
 * goes on nor ends, and [GONE] not at all, throwing as many providers do for a
 * document they no longer know.
 */
class OddDocumentsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor = when (val path = uri.lastPathSegment) {
        STREAM -> {
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            thread { ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { it.write(CONTENT) } }
            AssetFileDescriptor(readEnd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
        }
        STALLED -> {
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            stalledPipe = writeEnd
            thread { ParcelFileDescriptor.AutoCloseOutputStream(writeEnd.dup()).use { it.write(CONTENT) } }
            AssetFileDescriptor(readEnd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
        }
        WHOLE -> AssetFileDescriptor(file(CONTENT), 0, CONTENT.size.toLong())
        PART -> AssetFileDescriptor(file(PADDING + CONTENT + PADDING), PADDING.size.toLong(), CONTENT.size.toLong())
        else -> error("No document $path")
    }

    private fun file(bytes: ByteArray): ParcelFileDescriptor {
        val file = File.createTempFile("odd-", ".bin", checkNotNull(context).cacheDir)
        file.writeBytes(bytes)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
    }

    /** These documents have no names either, and asking for one fails like the rest. */
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? =
        error("No names")

    override fun getType(uri: Uri): String = "application/pdf"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0

    companion object {
        const val STREAM = "stream"
        const val WHOLE = "whole"
        const val PART = "part"
        const val STALLED = "stalled"

        /** The app's end of the latest [STALLED] pipe; closing it ends the stream. */
        @Volatile
        var stalledPipe: ParcelFileDescriptor? = null
        const val GONE = "gone"

        val CONTENT = ByteArray(200_000) { (it * 31 % 256).toByte() }
        private val PADDING = ByteArray(5_000) { 1 }

        fun uri(path: String): Uri = Uri.parse("content://eu.gn33.papricot.core.storage.test.odd/$path")
    }
}
