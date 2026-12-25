// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.ContentResolver
import android.net.Uri
import java.io.FileNotFoundException
import java.io.IOException

/** Small files the user picked for the app to read once, such as a certificate's. */
object PickedFiles {
    /** All of the file at [uri]; throws [IOException] if it cannot be read, or has more than [maxBytes]. Not on the main thread. */
    fun read(resolver: ContentResolver, uri: Uri, maxBytes: Int): ByteArray = askProvider {
        val stream = resolver.openInputStream(uri) ?: throw FileNotFoundException("No content for $uri")
        stream.use { input ->
            val buffer = ByteArray(maxBytes + 1)
            var size = 0
            while (size < buffer.size) {
                val read = input.read(buffer, size, buffer.size - size)
                if (read < 0) break
                size += read
            }
            if (size > maxBytes) throw IOException("More than $maxBytes bytes")
            buffer.copyOf(size).also { buffer.fill(0) }
        }
    }
}
