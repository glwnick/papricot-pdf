// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.settings.CustomColors
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.settings.ReadingMode
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class PageColorsTest {
    @Test
    fun aColorIsShownAsTheMatrixDrawsIt() {
        for (colors in listOf(PageColors.SEPIA, PageColors.NIGHT)) {
            assertThat(colors.shown(0x000000)).isEqualTo(colors.ink and 0xFFFFFF)
            assertThat(colors.shown(0xFFFFFF)).isEqualTo(colors.paper and 0xFFFFFF)
        }
        // On dark paper a color keeps its hue: blue stays blue.
        val blue = PageColors.NIGHT.shown(0x1565C0)
        assertThat(blue and 0xFF).isGreaterThan(blue shr 16 and 0xFF)
    }

    @Test
    fun whitePaperAndBlackInkLeaveEveryColorAsItIs() {
        val plain = PageColors(WHITE, BLACK)
        for (color in listOf(WHITE, BLACK, RED, LINK_BLUE, GRAY, 0xFF2E6B40.toInt())) {
            assertThat(plain.apply(color)).isEqualTo(color)
        }
    }

    @Test
    fun whiteBecomesPaperAndBlackInkInEveryMode() {
        for (colors in listOf(PageColors.NIGHT, PageColors.SEPIA, PageColors.DEFAULT_CUSTOM.let { PageColors(it.paper, it.ink) })) {
            assertNear(colors.apply(WHITE), colors.paper)
            assertNear(colors.apply(BLACK), colors.ink)
        }
    }

    @Test
    fun grayGoesBetweenPaperAndInk() {
        val sepia = PageColors.SEPIA.apply(GRAY)
        for (shift in listOf(RED_SHIFT, GREEN_SHIFT, BLUE_SHIFT)) {
            val ink = PageColors.SEPIA.ink.channel(shift)
            val paper = PageColors.SEPIA.paper.channel(shift)
            assertThat(sepia.channel(shift)).isIn(minOf(ink, paper)..maxOf(ink, paper))
        }
        // Night keeps grays gray.
        val night = PageColors.NIGHT.apply(GRAY)
        assertThat(abs(night.channel(RED_SHIFT) - night.channel(GREEN_SHIFT))).isAtMost(2)
        assertThat(abs(night.channel(GREEN_SHIFT) - night.channel(BLUE_SHIFT))).isAtMost(2)
    }

    @Test
    fun nightTurnsBrightnessOverButKeepsHues() {
        val red = PageColors.NIGHT.apply(RED)
        assertThat(red.channel(RED_SHIFT)).isGreaterThan(red.channel(GREEN_SHIFT))
        assertThat(red.channel(RED_SHIFT)).isGreaterThan(red.channel(BLUE_SHIFT))
        val blue = PageColors.NIGHT.apply(LINK_BLUE)
        assertThat(blue.channel(BLUE_SHIFT)).isGreaterThan(blue.channel(RED_SHIFT))
        assertThat(blue.channel(BLUE_SHIFT)).isGreaterThan(blue.channel(GREEN_SHIFT))
        // Dark colored text becomes light on the dark paper, so it can be read.
        for (color in listOf(red, blue)) assertThat(PageColors.contrast(color, PageColors.NIGHT.paper)).isGreaterThan(MIN_TEXT_CONTRAST)
    }

    @Test
    fun paperDarkerThanInkIsDark() {
        assertThat(PageColors.NIGHT.isDarkPaper).isTrue()
        assertThat(PageColors.SEPIA.isDarkPaper).isFalse()
        assertThat(PageColors(0xFF12203A.toInt(), 0xFFFFC870.toInt()).isDarkPaper).isTrue()
    }

    @Test
    fun theModesHaveColorsAndTheDocumentsOwnHasNone() {
        assertThat(PageColors.of(ReadingColors())).isNull()
        assertThat(PageColors.of(ReadingColors(ReadingMode.Night))).isEqualTo(PageColors.NIGHT)
        assertThat(PageColors.of(ReadingColors(ReadingMode.Sepia))).isEqualTo(PageColors.SEPIA)
        assertThat(PageColors.of(ReadingColors(ReadingMode.Custom)))
            .isEqualTo(PageColors(PageColors.DEFAULT_CUSTOM.paper, PageColors.DEFAULT_CUSTOM.ink))
        val own = CustomColors(WHITE, 0xFF1B2A49.toInt())
        assertThat(PageColors.of(ReadingColors(ReadingMode.Custom, own))).isEqualTo(PageColors(own.paper, own.ink))
        // Custom colors kept while another mode is on do not change it.
        assertThat(PageColors.of(ReadingColors(ReadingMode.Night, own))).isEqualTo(PageColors.NIGHT)
    }

    @Test
    fun theShippedModesHaveContrastToSpare() {
        for (colors in listOf(PageColors.NIGHT, PageColors.SEPIA, PageColors.DEFAULT_CUSTOM.let { PageColors(it.paper, it.ink) })) {
            assertThat(PageColors.contrast(colors.paper, colors.ink)).isGreaterThan(MIN_COMFORT_CONTRAST)
        }
        assertThat(PageColors.contrast(WHITE, BLACK)).isWithin(0.01f).of(21f)
        assertThat(PageColors.contrast(WHITE, WHITE)).isWithin(0.01f).of(1f)
    }

    @Test
    fun aPictureOverMostOfThePageIsAScanAndTakesTheColors() {
        val size = PageSize(600f, 800f)
        val photo = Rect(50f, 50f, 550f, 400f)
        val scan = Rect(0f, 0f, 600f, 800f)
        val nearlyAll = Rect(10f, 10f, 590f, 790f)
        assertThat(PageColors.NIGHT.keptAsTheyAre(listOf(photo, scan, nearlyAll), size)).containsExactly(photo)
    }

    /** Applies the color matrix as Android does: in channels of 0 to 255, clamped. */
    private fun PageColors.apply(color: Int): Int {
        val matrix = matrix()
        val input =
            floatArrayOf(
                color.channel(RED_SHIFT).toFloat(),
                color.channel(GREEN_SHIFT).toFloat(),
                color.channel(BLUE_SHIFT).toFloat(),
                255f
            )
        val out = IntArray(4) { row ->
            val value = (0 until 4).sumOf { (matrix[row * 5 + it] * input[it]).toDouble() } + matrix[row * 5 + 4]
            value.roundToInt().coerceIn(0, 255)
        }
        return (out[3] shl 24) or (out[0] shl RED_SHIFT) or (out[1] shl GREEN_SHIFT) or out[2]
    }

    private fun Int.channel(shift: Int): Int = this shr shift and 0xFF

    private fun assertNear(actual: Int, expected: Int) {
        for (shift in listOf(RED_SHIFT, GREEN_SHIFT, BLUE_SHIFT)) {
            assertThat(abs(actual.channel(shift) - expected.channel(shift))).isAtMost(1)
        }
        assertThat(actual ushr 24).isEqualTo(0xFF)
    }

    private companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val BLACK = 0xFF000000.toInt()
        const val GRAY = 0xFF808080.toInt()
        const val RED = 0xFFCC0000.toInt()
        const val LINK_BLUE = 0xFF0000EE.toInt()
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val BLUE_SHIFT = 0
        const val MIN_TEXT_CONTRAST = 3f
        const val MIN_COMFORT_CONTRAST = 10f
    }
}
