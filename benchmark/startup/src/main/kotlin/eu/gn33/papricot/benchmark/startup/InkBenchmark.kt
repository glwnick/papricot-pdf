// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import android.graphics.Point
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drawing ink (docs/adr/0040-ink.md): the frames drawn while a finger draws strokes on a page and each becomes an
 * annotation, held to the scroll benchmark's targets. Each iteration opens the text document and starts annotate mode
 * (not measured), then draws zigzag strokes across the first page with the pen.
 */
@RunWith(AndroidJUnit4::class)
class InkBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun drawStrokes() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Text)
            device.waitFor(By.res(ANNOTATE_BUTTON_ID)).click()
            device.waitFor(By.res(ANNOTATE_TOP_BAR_ID))
            device.waitForIdle()
        },
    ) {
        val width = device.displayWidth
        val height = device.displayHeight
        repeat(STROKES) { stroke ->
            val top = height * (FIRST_ROW + stroke * ROW) / FRACTIONS
            val corners = Array(CORNERS) { corner ->
                Point(
                    width * (LEFT + corner * (RIGHT - LEFT) / (CORNERS - 1)) / FRACTIONS,
                    top + if (corner % 2 == 0) 0 else height / ZIGZAG
                )
            }
            // Steps of 5 ms: a pointer moving as fast as a quick hand writes.
            device.swipe(corners, STEPS_PER_SEGMENT)
        }
        device.waitForIdle()
    }

    private companion object {
        /** The annotate button's and bar's test tags, which the app exposes as resource ids. */
        const val ANNOTATE_BUTTON_ID = "annotate_button"
        const val ANNOTATE_TOP_BAR_ID = "annotate_top_bar"
        const val ITERATIONS = 10
        const val STROKES = 6
        const val CORNERS = 7
        const val STEPS_PER_SEGMENT = 20

        /** Places as twentieths of the screen: strokes from a fifth to four fifths across, rows from a quarter down. */
        const val FRACTIONS = 20
        const val LEFT = 4
        const val RIGHT = 16
        const val FIRST_ROW = 5
        const val ROW = 2
        const val ZIGZAG = 25
    }
}
