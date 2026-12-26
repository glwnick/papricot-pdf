// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentResolver
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.IOException

/** What came of asking for a recent document. */
enum class DocumentAccess {
    Readable,

    /** The app may not read it any more: another app only lent it, or Android dropped the permission. It may well exist. */
    Ended,

    /** Its provider does not know it any more: it was deleted or moved. */
    Gone,
}

/** Whether a recent document can still be read, checked before opening it (ADR 0017). */
fun interface DocumentAvailability {
    /** Blocks briefly: call it off the main thread. */
    fun accessTo(uri: String): DocumentAccess
}

/**
 * Asks the document's provider for the file's name: a file that was deleted or moved has no row, and one the app may
 * no longer read throws a [SecurityException] (Android dropped the permission, or it never kept one).
 */
class ContentDocumentAvailability(private val resolver: ContentResolver) : DocumentAvailability {
    override fun accessTo(uri: String): DocumentAccess = try {
        val known = askProvider {
            resolver.query(uri.toUri(), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { it.moveToFirst() } == true
        }
        if (known) DocumentAccess.Readable else DocumentAccess.Gone
    } catch (expected: SecurityException) {
        DocumentAccess.Ended
    } catch (expected: IOException) {
        // The provider does not know the URI any more.
        DocumentAccess.Gone
    }
}
