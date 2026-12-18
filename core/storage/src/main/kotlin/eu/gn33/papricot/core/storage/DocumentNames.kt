// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.IOException

/**
 * The name the provider of [uri] gives the document, or null if it gives none or cannot be asked.
 *
 * Providers name their documents in [OpenableColumns.DISPLAY_NAME]. Android 9's media store leaves that empty for files
 * that are not music, pictures or videos, such as a PDF in Download, and knows only their title, the file name without
 * its extension: the name is then the title with the extension of the document's type.
 */
internal fun ContentResolver.documentName(uri: Uri): String? = try {
    askProvider { column(uri, OpenableColumns.DISPLAY_NAME) ?: mediaTitle(uri) }
} catch (expected: IOException) {
    null
} catch (expected: SecurityException) {
    null
}

private fun ContentResolver.mediaTitle(uri: Uri): String? {
    if (uri.authority != MediaStore.AUTHORITY) return null
    val title = column(uri, MediaStore.MediaColumns.TITLE) ?: return null
    val extension = getType(uri)?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
    return if (extension == null || title.endsWith(".$extension", ignoreCase = true)) title else "$title.$extension"
}

/** The value of [column] in the first row the provider of [uri] gives, if not blank. */
private fun ContentResolver.column(uri: Uri, column: String): String? =
    query(uri, arrayOf(column), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
    }?.takeIf { it.isNotBlank() }
