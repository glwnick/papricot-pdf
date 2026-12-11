// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Flinging through the page thumbnails of the 1,000-page text document (docs/adr/0020-thumbnails-panel.md), which must
 * be as smooth as flinging through the document itself ([ScrollBenchmark], the same flings). Each iteration opens the
 * document, its thumbnails and their sheet to its full height (not measured), then flings down three times and up once.
 */
@RunWith(AndroidJUnit4::class)
class ThumbnailsBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun flingThroughThumbnails() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = FLING_ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Text)
            device.waitFor(By.desc("More options")).click()
            device.waitFor(By.text("Page thumbnails")).click()
            device.waitFor(By.res(THUMBNAILS_ID)).swipe(Direction.UP, EXPANDING_SWIPE)
            device.waitForIdle()
        },
    ) {
        val grid = device.waitFor(By.res(THUMBNAILS_ID))
        // Flings start away from the screen edges, where system gestures would take them.
        grid.setGestureMargin(device.displayWidth / GESTURE_MARGIN_FRACTION)
        repeat(FLINGS_DOWN) { grid.fling(Direction.DOWN) }
        grid.fling(Direction.UP)
        device.waitForIdle()
    }

    private companion object {
        /** The grid's test tag, which the app exposes as its resource id. */
        const val THUMBNAILS_ID = "page_thumbnails"
        const val EXPANDING_SWIPE = 0.8f
        const val FLINGS_DOWN = 3
        const val GESTURE_MARGIN_FRACTION = 5

        /** As many as the scroll benchmark, which this is compared with. */
        const val FLING_ITERATIONS = 10
    }
}
