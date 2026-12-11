// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.home

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Decoded thumbnails of recent documents, kept for the life of the process, so home shows them at once when the user
 * comes back from a document. Hardware bitmaps, drawn as the pages are (no new GPU program, ADR 0010). A thumbnail is
 * stored again when its document is opened again, which also changes its [Key].
 *
 * One is decoded at a time: decoding a screenful together took the CPU from home's first frame on Android 9 (each of
 * nine took about 60 ms, side by side), and one after another they still arrive within a few frames.
 */
internal object ThumbnailImages {
    data class Key(val uri: String, val lastOpenedAt: Long)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val decoding = Dispatchers.IO.limitedParallelism(1)

    /** Used only on the main thread. */
    private val decoded = LruCache<Key, ImageBitmap>(MAX_DECODED)

    fun cached(key: Key): ImageBitmap? = decoded[key]

    /** Decodes [file] off the main thread and keeps it as [key]; null if it cannot be decoded. */
    suspend fun decode(key: Key, file: File): ImageBitmap? {
        val image = withContext(decoding) {
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.HARDWARE }
            BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()
        }
        return image?.also { decoded.put(key, it) }
    }

    /** About three screens of rows; each is a few hundred kilobytes of graphics memory at most. */
    private const val MAX_DECODED = 48
}
