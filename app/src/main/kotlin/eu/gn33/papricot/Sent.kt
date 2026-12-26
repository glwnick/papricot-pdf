// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import androidx.core.content.IntentCompat

/** What another app sent. */
sealed interface Sent {
    /** The PDF at [uri], to view or edit, or shared. */
    data class Document(val uri: Uri) : Sent

    /** Files to be put into one document: several, shared together, or [onlyPictures], which may be one. */
    data class Files(val uris: List<Uri>, val onlyPictures: Boolean) : Sent

    companion object {
        /** What [intent] carries for this app; null if nothing. */
        fun of(intent: Intent): Sent? = when (intent.action) {
            Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data?.let(::Document)
            Intent.ACTION_SEND -> readable {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            }?.let { if (intent.isOfPictures) Files(listOf(it), onlyPictures = true) else Document(it) }
            Intent.ACTION_SEND_MULTIPLE -> severalOf(intent)
            else -> null
        }

        /** Some apps send even one PDF as several files. */
        private fun severalOf(intent: Intent): Sent? {
            // Before Android 13 the list may hold anything.
            val sent: List<*>? = readable { IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) }
            val uris = sent.orEmpty().filterIsInstance<Uri>()
            val only = uris.singleOrNull()
            return when {
                uris.isEmpty() -> null
                only != null && intent.type == PDF_TYPE -> Document(only)
                else -> Files(uris, intent.isOfPictures)
            }
        }

        /** What several files have in common is the type of the whole. */
        private val Intent.isOfPictures get() = type.orEmpty().startsWith("image/")

        /** Null for extras only the sender can read; there is nothing to open in them. */
        private fun <T> readable(read: () -> T?): T? = try {
            read()
        } catch (expected: BadParcelableException) {
            null
        }

        private const val PDF_TYPE = "application/pdf"
    }
}
