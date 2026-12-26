// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Flinging through a document: `PLAN.md` section 7, under 1% janky frames. Each iteration opens the 1,000-page text
 * document and moves it a little, which hides the system bars (not measured), then flings down it three times and up
 * once, so pages scroll in that were never rendered and renders are cancelled as they fly past. Frame timing covers
 * everything the app draws meanwhile.
 */
@RunWith(AndroidJUnit4::class)
class ScrollBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun flingThroughTextDocument() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = FLING_ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Text)
            // Moving the document hides the system bars; done before measuring, so every iteration measures flinging
            // alone. On the Android 9 emulator the first frames of a fling wait for the system's buffers, and with the
            // bars' change among them the 90th percentile fell on either side of those frames from one run to the next.
            canvas().scroll(Direction.DOWN, SETUP_SCROLL)
            device.waitForIdle()
        },
    ) {
        repeat(FLINGS_DOWN) { canvas().fling(Direction.DOWN) }
        canvas().fling(Direction.UP)
        device.waitForIdle()
    }

    /**
     * The document canvas as it is now, found again for each fling: the accessibility node of an earlier search goes
     * stale when the tree is built again as the pages move (seen in the Baseline Profile's journey, 2026-12-08).
     */
    private fun MacrobenchmarkScope.canvas(): UiObject2 =
        checkNotNull(device.findObject(By.res(CANVAS_ID))) { "The document canvas is not on screen" }.apply {
            // Flings start away from the screen edges, where system gestures would take them.
            // Above the bar at the bottom, which takes the touches on it.
            val side = device.displayWidth / GESTURE_MARGIN_FRACTION
            setGestureMargins(side, side, side, device.displayHeight / GESTURE_MARGIN_FRACTION)
        }

    private companion object {
        /** The canvas's test tag, which the app exposes as its resource id. */
        const val CANVAS_ID = "document_canvas"
        const val FLINGS_DOWN = 3
        const val GESTURE_MARGIN_FRACTION = 5

        /** A short scroll, a fifth of the canvas, before measuring. */
        const val SETUP_SCROLL = 0.2f

        /** Each iteration has hundreds of frames, so fewer iterations than for startup keep percentiles steady. */
        const val FLING_ITERATIONS = 10
    }
}
