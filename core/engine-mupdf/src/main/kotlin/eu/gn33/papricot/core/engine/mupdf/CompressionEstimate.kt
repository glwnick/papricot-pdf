// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import eu.gn33.papricot.core.engine.api.CompressionLevel

/**
 * How many bytes pictures take at a level, without encoding all of them (docs/adr/0076-compressing.md): those of a kind get
 * smaller alike, so enough of each kind are encoded to know how much. Few pictures are all encoded, and the sum is then exact.
 */
internal class CompressionEstimate(private val level: CompressionLevel, private val encode: (Picture) -> Long?) {
    /** The bytes saved on [pictures] together. */
    fun savedOn(pictures: List<Picture>): Long {
        val total = pictures.sumOf { it.pixels }
        return pictures.groupBy { it.kind to (it.scaleAt(level) < 1) }.values.sumOf { alike ->
            val budget = (BUDGET_PIXELS.toDouble() * alike.sumOf { it.pixels } / total).toLong()
            savedOnAlike(alike, budget)
        }
    }

    private fun savedOnAlike(pictures: List<Picture>, budget: Long): Long {
        val pixels = pictures.sumOf { it.pixels }
        val count = if (pixels <= budget) pictures.size else (pictures.size * budget / pixels).toInt().coerceAtLeast(FEWEST)
        if (count >= pictures.size) return pictures.sumOf(::savedOn)
        val chosen = spread(pictures, count)
        val share = chosen.sumOf(::savedOn).toDouble() / chosen.sumOf { it.length }
        return (pictures.sumOf { it.length } * share).toLong()
    }

    private fun savedOn(picture: Picture): Long = picture.length - (encode(picture) ?: picture.length)

    /** About [count] of [pictures], from the largest to the smallest, a large one more likely as it counts for more. */
    private fun spread(pictures: List<Picture>, count: Int): List<Picture> {
        val sorted = pictures.sortedByDescending { it.length }
        val interval = pictures.sumOf { it.length }.toDouble() / count
        var next = interval / 2
        var passed = 0L
        return sorted.filter { picture ->
            passed += picture.length
            (passed > next).also { if (it) while (next < passed) next += interval }
        }
    }

    private companion object {
        /** About ten scanned pages, which take a phone a few seconds. */
        const val BUDGET_PIXELS = 48L shl 20

        const val FEWEST = 3
    }
}
