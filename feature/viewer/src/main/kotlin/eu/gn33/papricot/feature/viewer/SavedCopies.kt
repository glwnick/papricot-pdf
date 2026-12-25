// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.net.Uri
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.net.toUri

/**
 * The copies the document shown was saved into since it was opened, each from the one before (docs/adr/0036-saving.md). The
 * app follows them, so a screen made again shows the copy and not the document it was made from.
 */
class SavedCopies internal constructor() {
    private val savedInto = mutableStateMapOf<String, String>()

    /** Where the document opened from [uri] is now: in the copy it was saved into last, or at [uri] still. */
    fun whereIs(uri: Uri): Uri = generateSequence(uri.toString()) { savedInto[it] }.last().toUri()

    /** The document at [from] is the one at [copy] now. */
    internal fun saved(from: String?, copy: String) {
        if (from != null && from != copy) savedInto[from] = copy
        // The end of the way, also when a document is saved back over the one it came from.
        savedInto.remove(copy)
    }

    internal fun clear() = savedInto.clear()
}
