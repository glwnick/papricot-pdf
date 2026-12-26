// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import eu.gn33.papricot.core.testing.engine.PagesDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import java.io.File
import java.io.OutputStream

/**
 * The documents of another app, such as a messenger: only who it sends one to can read it, and only as long as Android
 * keeps that grant. What is at an address is named after its last part, and is a copy of `smoke.pdf` but for [PAGES],
 * [PROTECTED] and pictures, which are blue.
 */
class LendingProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val app = checkNotNull(context)
        val file = File.createTempFile("lent-", null, app.cacheDir)
        val asset = when (val name = uri.lastPathSegment.orEmpty()) {
            PAGES -> PagesDocument.ASSET
            PROTECTED -> SmokeDocument.PROTECTED_ASSET
            else -> if (name.endsWith(PICTURE)) null else SmokeDocument.ASSET
        }
        file.outputStream().use { out ->
            if (asset == null) draw(out) else app.assets.open(asset).use { it.copyTo(out) }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).also { file.delete() }
    }

    private fun draw(out: OutputStream) {
        val picture = Bitmap.createBitmap(PICTURE_WIDTH, PICTURE_HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        check(picture.compress(Bitmap.CompressFormat.PNG, QUALITY, out))
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(uri.lastPathSegment)) }

    override fun getType(uri: Uri): String = if (uri.lastPathSegment.orEmpty().endsWith(PICTURE)) "image/png" else "application/pdf"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0

    companion object {
        const val PAGES = "pages.pdf"
        const val PROTECTED = "protected.pdf"
        const val PICTURE = ".png"
        private const val PICTURE_WIDTH = 300
        private const val PICTURE_HEIGHT = 400
        private const val QUALITY = 100

        fun uri(name: String): Uri = Uri.parse("content://eu.gn33.papricot.e2e.lending/$name")
    }
}
