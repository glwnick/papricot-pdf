// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

/**
 * The pages [text] names, of a document of [count]: those of its [rangesIn] in that order, each once. Null if it names
 * none, or one that is not there.
 */
internal fun pagesIn(text: String, count: Int): List<Int>? = rangesIn(text, count)?.flatten()?.distinct()

/**
 * The pages, from 0, of each part of [text], numbers and ranges of them as in "1-3, 5", of a document of [count]. A range
 * may go down, or leave out where it ends: "8-" is the eighth and all after it. Null if it names none, or one that is not
 * there.
 */
internal fun rangesIn(text: String, count: Int): List<List<Int>>? {
    val parts = text.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
    return parts.map { rangeIn(it, count) ?: return null }.ifEmpty { null }
}

private fun rangeIn(part: String, count: Int): List<Int>? {
    val ends = part.split(DASH).map { it.trim() }
    val first = pageNumbered(ends.first(), count)
    val last = when {
        ends.size == 1 -> first
        ends.size == 2 && ends.last().isEmpty() -> count
        ends.size == 2 -> pageNumbered(ends.last(), count)
        else -> null
    }
    if (first == null || last == null) return null
    return (if (first <= last) first..last else first downTo last).map { it - 1 }
}

private fun pageNumbered(text: String, count: Int): Int? = text.toIntOrNull()?.takeIf { it in 1..count }

/** Those of keyboards and of texts one may paste from. */
private val DASH = Regex("[-\u2010-\u2013\u2212]")
