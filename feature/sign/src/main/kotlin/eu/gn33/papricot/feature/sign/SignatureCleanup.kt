// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

/** A picture as its pixels, [argb] row by row, not premultiplied. */
class Pixels(val argb: IntArray, val width: Int, val height: Int) {
    init {
        require(argb.size == width * height) { "${argb.size} pixels are not $width by $height" }
    }
}

/**
 * Finds the signature in a picture of one (docs/adr/0057-signature-vault.md): the paper, whatever its shade and the shadows
 * on it, becomes transparent, the ink takes one even color, specks go, and what is left is cropped to the ink. A picture
 * that already has a transparent background keeps its pixels, and is only cropped.
 */
object SignatureCleanup {
    /**
     * The signature in [picture]; null if there is no ink in it. [strength], from 0 to 1, says how much darker than the paper
     * ink must be: more removes more of the background.
     */
    fun signatureIn(picture: Pixels, strength: Float = DEFAULT_STRENGTH): Pixels? {
        val argb = picture.argb
        val clear = argb.count { it ushr ALPHA_SHIFT < HALF }
        if (clear > argb.size * TRANSPARENT_SHARE) return cropped(picture)
        val light = IntArray(argb.size) { lightOf(argb[it]) }
        val paper = PaperShade.of(LightMap(light, picture.width, picture.height))
        val least = LEAST_CONTRAST + strength.coerceIn(0f, 1f) * CONTRAST_RANGE
        val alpha = IntArray(argb.size) { index ->
            val shade = paper.at(index % picture.width, index / picture.width)
            val contrast = (shade - light[index]) / shade
            ((contrast - least) / FULL_CONTRAST * BYTE).toInt().coerceIn(0, BYTE)
        }
        Specks(alpha, picture.width, picture.height).remove()
        val darkest = alpha.max()
        if (darkest < VISIBLE) return null
        // Faint ink, as a pencil's, is made as opaque as any: its color stays its own.
        for (index in alpha.indices) alpha[index] = alpha[index] * BYTE / darkest
        val ink = inkColor(argb, alpha)
        return cropped(Pixels(IntArray(argb.size) { (alpha[it] shl ALPHA_SHIFT) or ink }, picture.width, picture.height))
    }

    /** [picture] without the clear rows and columns around its ink, but for a pixel; null if it is all clear. */
    fun cropped(picture: Pixels): Pixels? {
        var left = picture.width
        var top = picture.height
        var right = -1
        var bottom = -1
        for (y in 0 until picture.height) {
            for (x in 0 until picture.width) {
                if (picture.argb[y * picture.width + x] ushr ALPHA_SHIFT >= VISIBLE) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    top = minOf(top, y)
                    bottom = y
                }
            }
        }
        if (right < 0) return null
        left = (left - 1).coerceAtLeast(0)
        top = (top - 1).coerceAtLeast(0)
        val width = (right + 1).coerceAtMost(picture.width - 1) - left + 1
        val height = (bottom + 1).coerceAtMost(picture.height - 1) - top + 1
        val pixels = IntArray(width * height)
        for (y in 0 until height) picture.argb.copyInto(
            pixels,
            y * width,
            (top + y) * picture.width + left,
            (top + y) * picture.width + left + width
        )
        return Pixels(pixels, width, height)
    }

    /** The mean color of the pixels that are surely ink, without alpha; there must be one. */
    private fun inkColor(argb: IntArray, alpha: IntArray): Int {
        val sums = LongArray(CHANNELS)
        var count = 0
        for (index in argb.indices) {
            if (alpha[index] < SURE) continue
            for (channel in 0 until CHANNELS) sums[channel] += (argb[index] shr channel * BITS and BYTE).toLong()
            count++
        }
        return (0 until CHANNELS).fold(0) { color, channel -> color or ((sums[channel] / count).toInt() shl channel * BITS) }
    }

    /** How light a pixel is, from 0 to 255, clear ones showing white paper. */
    private fun lightOf(argb: Int): Int {
        val alpha = argb ushr ALPHA_SHIFT
        val light = (RED * (argb shr 2 * BITS and BYTE) + GREEN * (argb shr BITS and BYTE) + BLUE * (argb and BYTE)) / PER_MILLE
        return (light * alpha + BYTE * (BYTE - alpha)) / BYTE
    }

    const val DEFAULT_STRENGTH: Float = 0.3f
    private const val LEAST_CONTRAST = 0.05f
    private const val CONTRAST_RANGE = 0.35f

    /** How much more contrast than the least makes ink fully opaque. */
    private const val FULL_CONTRAST = 0.25f
    private const val TRANSPARENT_SHARE = 0.05f
    private const val ALPHA_SHIFT = 24
    private const val HALF = 128
    private const val VISIBLE = 32
    private const val SURE = 230
    private const val BYTE = 255
    private const val BITS = 8
    private const val CHANNELS = 3
    private const val RED = 299
    private const val GREEN = 587
    private const val BLUE = 114
    private const val PER_MILLE = 1000
}

/**
 * How light the paper is at each place of a picture, so a shadow across it is not taken for ink: the lightest tenth of each
 * of a grid of blocks, or of a block beside it where ink fills one, and between blocks' middles what lies between them.
 */
internal class PaperShade private constructor(private val shades: Array<FloatArray>, private val block: Int) {
    fun at(x: Int, y: Int): Float {
        val column = ((x - block / 2f) / block).coerceIn(0f, shades[0].lastIndex.toFloat())
        val row = ((y - block / 2f) / block).coerceIn(0f, shades.lastIndex.toFloat())
        val left = column.toInt()
        val top = row.toInt()
        val right = minOf(left + 1, shades[0].lastIndex)
        val below = minOf(top + 1, shades.lastIndex)
        val upper = between(shades[top][left], shades[top][right], column - left)
        val lower = between(shades[below][left], shades[below][right], column - left)
        return between(upper, lower, row - top)
    }

    private fun between(from: Float, to: Float, share: Float) = from + (to - from) * share

    companion object {
        fun of(picture: LightMap): PaperShade {
            val (width, height) = picture.width to picture.height
            val block = (maxOf(width, height) / BLOCKS_ACROSS).coerceAtLeast(MIN_BLOCK)
            val columns = (width + block - 1) / block
            val rows = (height + block - 1) / block
            val own = Array(
                rows
            ) { row -> FloatArray(columns) { column -> picture.lightest(column * block, row * block, block) } }
            val shades = Array(rows) { row ->
                FloatArray(columns) { column ->
                    var shade = 1f
                    for (y in maxOf(0, row - 1)..minOf(rows - 1, row + 1)) {
                        for (x in maxOf(0, column - 1)..minOf(columns - 1, column + 1)) shade = maxOf(shade, own[y][x])
                    }
                    // Far darker than a block beside it, it is full of ink, not in a shadow.
                    if (own[row][column] < shade * FULL_OF_INK) shade else own[row][column]
                }
            }
            return PaperShade(shades, block)
        }

        private const val BLOCKS_ACROSS = 24
        private const val MIN_BLOCK = 8
        private const val FULL_OF_INK = 0.45f
    }
}

/** How light each pixel of a picture is, from 0 to 255, row by row. */
internal class LightMap(private val light: IntArray, val width: Int, val height: Int) {
    /** What a tenth of the pixels of the [block] pixels wide square at [left], [top] are at least as light as. */
    fun lightest(left: Int, top: Int, block: Int): Float {
        val counts = IntArray(LEVELS)
        val right = minOf(left + block, width)
        val bottom = minOf(top + block, height)
        for (y in top until bottom) for (x in left until right) counts[light[y * width + x]]++
        var wanted = (right - left) * (bottom - top) / TENTH
        for (level in LEVELS - 1 downTo 1) {
            wanted -= counts[level]
            if (wanted < 0) return level.toFloat()
        }
        return 1f
    }

    private companion object {
        const val LEVELS = 256
        const val TENTH = 10
    }
}

/** Takes specks of dust and paper grain out of a picture of ink, [alpha], [width] by [height]: patches far smaller than the largest. */
internal class Specks(private val alpha: IntArray, private val width: Int, private val height: Int) {
    private val patchOf = IntArray(alpha.size)
    private val waiting = IntArray(alpha.size)

    /** Clears every patch with less than a share of the ink of the largest. */
    fun remove() {
        // Patches count from 1: 0 is a pixel without ink, or not looked at yet.
        val sizes = arrayListOf(0)
        for (start in alpha.indices) if (isNew(start)) sizes += fill(start, sizes.size)
        val least = maxOf(MIN_PIXELS, (sizes.max() * LEAST_SHARE).toInt())
        for (index in alpha.indices) if (sizes[patchOf[index]] < least) alpha[index] = 0
    }

    private fun isNew(index: Int) = alpha[index] != 0 && patchOf[index] == 0

    /** Marks the ink that touches [start] as [patch], and returns how many pixels it is. */
    private fun fill(start: Int, patch: Int): Int {
        var end = 0
        fun mark(index: Int) {
            patchOf[index] = patch
            waiting[end++] = index
        }
        mark(start)
        var next = 0
        while (next < end) {
            val at = waiting[next++]
            val columns = maxOf(0, at % width - 1)..minOf(width - 1, at % width + 1)
            for (y in maxOf(0, at / width - 1)..minOf(height - 1, at / width + 1)) {
                for (x in columns) if (isNew(y * width + x)) mark(y * width + x)
            }
        }
        return end
    }

    private companion object {
        const val MIN_PIXELS = 6

        /** The dot of an i is about a hundredth of the ink of a word; dust is less. */
        const val LEAST_SHARE = 0.003f
    }
}
