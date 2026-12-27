// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.content.Context
import android.text.format.Formatter
import androidx.core.text.BidiFormatter

/**
 * [text] to put in a sentence, whichever way either runs: it keeps its own direction and changes nothing around it. As it is
 * when the app's language and the text both run left to right.
 *
 * Android's own formatters add marks for a sentence that runs as the app's language does, which one not translated does not:
 * "About 1.2 kB, 25% smaller" became "About 25% ,1.2 kB smaller".
 */
fun isolated(text: String): String {
    val plain = text.filterNot { it in DIRECTION_MARKS }
    return if (BidiFormatter.getInstance().unicodeWrap(plain) == plain) plain else "$ISOLATE$plain$END_ISOLATE"
}

/** The size of a file of [bytes] to put in a sentence, such as "1.2 MB", or with more digits unless [short]. */
fun fileSizeText(context: Context, bytes: Long, short: Boolean = true): String =
    isolated(if (short) Formatter.formatShortFileSize(context, bytes) else Formatter.formatFileSize(context, bytes))

private const val ISOLATE = '\u2068'
private const val END_ISOLATE = '\u2069'

/** Marks, embeddings, overrides and isolates (Unicode's Bidi_Control). */
private val DIRECTION_MARKS = setOf('\u061C', '\u200E', '\u200F') + ('\u202A'..'\u202E') + ('\u2066'..'\u2069')
