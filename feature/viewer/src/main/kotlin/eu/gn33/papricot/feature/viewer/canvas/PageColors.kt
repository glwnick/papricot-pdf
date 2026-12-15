// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.settings.CustomColors
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.settings.ReadingMode
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The colors pages are drawn in by a reading mode (ADR 0025): white paper becomes [paper] and black ink becomes [ink], as
 * opaque ARGB colors. With paper darker than ink, the page is turned over: light becomes dark and dark light, while each
 * color keeps its hue, so blue links stay blue and red notes red. Pictures keep their own colors.
 *
 * All of it is one color matrix applied while drawing, so changing the mode never renders a page again.
 */
data class PageColors(val paper: Int, val ink: Int) {
    /** Whether the paper is darker than the ink, so the page is turned over, light for dark. */
    val isDarkPaper: Boolean get() = luminance(paper) < luminance(ink)

    /**
     * The 4 by 5 color matrix of these colors, by rows, as Android's `ColorMatrix` takes it: the last column adds to
     * channels from 0 to 255.
     *
     * Each channel of the result goes from [ink] at 0 to [paper] at 1 of what the page shows in that channel, so white
     * becomes paper and black ink. On dark paper that turns every color's brightness over, and with it its hue, to the
     * opposite one; so the page is first turned half way round the color wheel, which keeps brightness, and colors keep
     * their hue.
     */
    fun matrix(): FloatArray {
        val matrix = FloatArray(MATRIX_SIZE)
        val turn = if (isDarkPaper) HALF_TURN else IDENTITY
        for (channel in 0 until CHANNELS) {
            val from = component(ink, channel)
            val to = component(paper, channel)
            for (input in 0 until CHANNELS) matrix[channel * COLUMNS + input] = (to - from) * turn[channel][input]
            matrix[channel * COLUMNS + OFFSET] = from * MAX_CHANNEL
        }
        matrix[ALPHA * COLUMNS + ALPHA] = 1f
        return matrix
    }

    /** How opaque RGB [color] (`0xRRGGBB`) on a page looks in these colors, as [matrix] draws it. */
    fun shown(color: Int): Int {
        val matrix = matrix()
        val input = floatArrayOf(
            (color shr RED_SHIFT and MAX_CHANNEL.toInt()).toFloat(),
            (color shr (RED_SHIFT - BITS_PER_CHANNEL) and MAX_CHANNEL.toInt()).toFloat(),
            (color and MAX_CHANNEL.toInt()).toFloat(),
            MAX_CHANNEL,
        )
        var shown = 0
        for (channel in 0 until CHANNELS) {
            var value = matrix[channel * COLUMNS + OFFSET]
            for (index in input.indices) value += matrix[channel * COLUMNS + index] * input[index]
            shown = shown shl BITS_PER_CHANNEL or value.roundToInt().coerceIn(0, MAX_CHANNEL.toInt())
        }
        return shown
    }

    /**
     * Which of [pictures] on a page of [size] keep their own colors: all but one that covers most of the page, a scan, whose
     * paper and text are to be read in these colors like any other page's.
     */
    fun keptAsTheyAre(pictures: List<Rect>, size: PageSize): List<Rect> {
        val page = size.width * size.height
        return pictures.filter { it.width * it.height < SCAN_SHARE * page }
    }

    companion object {
        /** Night: light gray ink on near-black paper, soft for dark rooms, with contrast to spare (12.2 to 1). */
        val NIGHT: PageColors = PageColors(0xFF1C1C1C.toInt(), 0xFFDADADA.toInt())

        /** Sepia: dark brown ink on warm paper (11.0 to 1). */
        val SEPIA: PageColors = PageColors(0xFFF4ECD8.toInt(), 0xFF3B2F25.toInt())

        /** The custom mode's colors until the reader picks their own: amber ink on navy paper. */
        val DEFAULT_CUSTOM: CustomColors = CustomColors(0xFF12203A.toInt(), 0xFFFFC870.toInt())

        /** The colors of [reading]; null for the document's own colors. */
        fun of(reading: ReadingColors): PageColors? = when (reading.mode) {
            ReadingMode.Original -> null
            ReadingMode.Night -> NIGHT
            ReadingMode.Sepia -> SEPIA
            ReadingMode.Custom -> (reading.custom ?: DEFAULT_CUSTOM).let { PageColors(it.paper, it.ink) }
        }

        /** The contrast of [first] against [second], from 1 to 21, as WCAG measures it. */
        fun contrast(first: Int, second: Int): Float {
            val lighter = maxOf(luminance(first), luminance(second))
            val darker = minOf(luminance(first), luminance(second))
            return ((lighter + CONTRAST_OFFSET) / (darker + CONTRAST_OFFSET)).toFloat()
        }

        /** The relative luminance of an ARGB [color], from 0 for black to 1 for white (WCAG). */
        fun luminance(color: Int): Double = LUMA.indices.sumOf { channel -> LUMA[channel] * linear(component(color, channel)) }

        /** A picture covering at least this share of its page is a scan of the page. */
        const val SCAN_SHARE: Float = 0.8f

        private fun component(color: Int, channel: Int): Float =
            (color shr (RED_SHIFT - channel * BITS_PER_CHANNEL) and MAX_CHANNEL.toInt()) / MAX_CHANNEL

        private fun linear(value: Float): Double =
            if (value <= SRGB_KNEE) {
                (value / SRGB_SLOPE).toDouble()
            } else {
                ((value + SRGB_OFFSET) / (1 + SRGB_OFFSET)).toDouble().pow(
                    SRGB_GAMMA
                )
            }

        private val IDENTITY = Array(CHANNELS) { row -> FloatArray(CHANNELS) { if (it == row) 1f else 0f } }

        /**
         * The hue rotation by half a turn of the W3C's filter effects (`hue-rotate(180deg)`), which keeps a color's
         * luminance: each row adds up to 1, so grays stay as they are.
         */
        private val HALF_TURN = arrayOf(
            floatArrayOf(-0.574f, 1.430f, 0.144f),
            floatArrayOf(0.426f, 0.430f, 0.144f),
            floatArrayOf(0.426f, 1.430f, -0.856f),
        )

        private const val CHANNELS = 3
        private const val COLUMNS = 5
        private const val OFFSET = 4
        private const val ALPHA = 3
        private const val MATRIX_SIZE = 20
        private const val MAX_CHANNEL = 255f
        private const val RED_SHIFT = 16
        private const val BITS_PER_CHANNEL = 8

        private val LUMA = doubleArrayOf(0.2126, 0.7152, 0.0722)
        private const val CONTRAST_OFFSET = 0.05
        private const val SRGB_KNEE = 0.04045f
        private const val SRGB_SLOPE = 12.92f
        private const val SRGB_OFFSET = 0.055f
        private const val SRGB_GAMMA = 2.4
    }
}
