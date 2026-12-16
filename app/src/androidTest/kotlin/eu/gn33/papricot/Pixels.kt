// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import kotlin.math.abs

/** Opaque pixels of an image [width] by [height], for comparing what the app draws with what the engine draws. */
internal class Pixels(val width: Int, val height: Int, at: (x: Int, y: Int) -> Int) {
    val colors = IntArray(width * height) { at(it % width, it / width) }

    fun at(x: Int, y: Int): Int? = if (x in 0 until width && y in 0 until height) colors[y * width + x] else null

    /** How many pixels differ from [other]'s. */
    fun differsFrom(other: Pixels): Int = colors.indices.count { colors[it] != other.colors[it] }
}

/**
 * The pixels of [from] that no pixel of [to] within one pixel looks like, nor a blend of two of them: an edge that falls
 * between two pixels may be drawn a little on either, or mixed into both.
 */
internal fun unmatched(from: Pixels, to: Pixels): List<String> = buildList {
    // The first ones, which say enough.
    for (y in 0 until from.height) {
        for (x in 0 until from.width) {
            val color = from.at(x, y) ?: continue
            val around = (-1..1).flatMap { dy -> (-1..1).mapNotNull { dx -> to.at(x + dx, y + dy) } }
            if (around.none { close(color, it) } && around.none { a -> around.any { b -> blends(color, a, b) } }) {
                add("($x, $y) ${hex(color)}, near it ${around.joinToString(transform = ::hex)}")
            }
        }
    }
}.take(MAX_REPORTED)

private fun hex(color: Int) = "#%06X".format(color and RGB)

private fun close(a: Int, b: Int): Boolean = CHANNELS.all { shift -> abs(a.channel(shift) - b.channel(shift)) <= COLOR_TOLERANCE }

/** Whether [color] is close to [a] and [b] mixed in some measure. */
private fun blends(color: Int, a: Int, b: Int): Boolean {
    val along = CHANNELS.sumOf { (color.channel(it) - b.channel(it)) * (a.channel(it) - b.channel(it)) }.toFloat()
    val length = CHANNELS.sumOf { (a.channel(it) - b.channel(it)).let { d -> d * d } }
    val t = if (length == 0) 0f else (along / length).coerceIn(0f, 1f)
    return CHANNELS.all { shift ->
        abs(color.channel(shift) - (t * a.channel(shift) + (1 - t) * b.channel(shift))) <= COLOR_TOLERANCE
    }
}

private fun Int.channel(shift: Int) = this ushr shift and BYTE

private const val BYTE = 0xFF
private const val RGB = 0xFFFFFF
private val CHANNELS = 0..16 step 8

/** How far a pixel's channels may differ and it still looks alike: edges are smoothed a little differently. */
private const val COLOR_TOLERANCE = 64
private const val MAX_REPORTED = 20
