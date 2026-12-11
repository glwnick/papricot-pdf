// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException

/** Whether a recent document can still be read, checked before opening it (ADR 0017). */
fun interface DocumentAvailability {
    /** Blocks briefly: call it off the main thread. */
    fun isAvailable(uri: String): Boolean
}

/**
 * Asks the document's provider for the file's name: a file that was deleted or moved has no row, and one the app may
 * no longer read throws a [SecurityException] (Android dropped the permission, or it never kept one).
 */
class ContentDocumentAvailability(private val resolver: ContentResolver) : DocumentAvailability {
    override fun isAvailable(uri: String): Boolean = try {
        askProvider {
            resolver.query(Uri.parse(uri), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { it.moveToFirst() } == true
        }
    } catch (expected: SecurityException) {
        false
    } catch (expected: IOException) {
        // The provider does not know the URI any more.
        false
    }
}
