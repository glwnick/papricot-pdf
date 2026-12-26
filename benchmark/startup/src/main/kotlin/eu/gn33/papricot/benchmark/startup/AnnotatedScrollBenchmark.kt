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
 * Scrolling past a page with 10,000 annotations (docs/adr/0048-editing-performance.md), which must stay as smooth as
 * any other: each iteration opens the hundred-page annotated document and moves it a little (not measured), then flings
 * down past the annotated tenth page and back up past it. The document is long enough that no fling reaches its end.
 */
@RunWith(AndroidJUnit4::class)
class AnnotatedScrollBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun flingPastTenThousandAnnotations() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = FLING_ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Annotated)
            // Hides the system bars before measuring, as the scroll benchmark does.
            canvas().scroll(Direction.DOWN, SETUP_SCROLL)
            device.waitForIdle()
        },
    ) {
        repeat(FLINGS) { canvas().fling(Direction.DOWN) }
        repeat(FLINGS) { canvas().fling(Direction.UP) }
        device.waitForIdle()
    }

    /** The document canvas, found again for each fling, as the scroll benchmark does. */
    private fun MacrobenchmarkScope.canvas(): UiObject2 =
        checkNotNull(device.findObject(By.res(CANVAS_ID))) { "The document canvas is not on screen" }.apply {
            // Above the bar at the bottom, which takes the touches on it.
            val side = device.displayWidth / GESTURE_MARGIN_FRACTION
            setGestureMargins(side, side, side, device.displayHeight / GESTURE_MARGIN_FRACTION)
        }

    private companion object {
        const val CANVAS_ID = "document_canvas"
        const val FLINGS = 3
        const val GESTURE_MARGIN_FRACTION = 5
        const val SETUP_SCROLL = 0.2f
        const val FLING_ITERATIONS = 10
    }
}
