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
 * Dragging a page through the 1,000-page text document in the organizer (docs/adr/0066-organizing-pages.md), which must be
 * as smooth as flinging through its thumbnails ([ThumbnailsBenchmark]). Each iteration opens the document and the organizer
 * (not measured), holds a page, carries it over the others to the bottom edge, where the pages scroll on under it for a
 * while, and lets it go.
 */
@RunWith(AndroidJUnit4::class)
class OrganizeBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun dragAPage() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = DRAG_ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Text)
            device.waitFor(By.res(ORGANIZE_BUTTON_ID)).click()
            device.waitFor(By.res(GRID_ID))
            device.waitForIdle()
        },
    ) {
        val grid = device.waitFor(By.res(GRID_ID)).visibleBounds
        val from = Point(grid.left + grid.width() / COLUMN, grid.top + grid.height() / ROW)
        val across = Point(grid.right - grid.width() / COLUMN, grid.centerY())
        val edge = Point(grid.centerX(), grid.bottom - 1)
        // A segment between the same two points holds the finger there.
        val path = arrayOf(from, from, across, edge) + Array(EDGE_SEGMENTS) { edge }
        check(device.swipe(path, SEGMENT_STEPS)) { "The page could not be dragged" }
        device.waitFor(By.desc("Undo").enabled(true))
        device.waitForIdle()
    }

    private companion object {
        /** The app's test tags, which it exposes as resource ids. */
        const val ORGANIZE_BUTTON_ID = "organize_button"
        const val GRID_ID = "organize_grid"

        /** Within the first page of the grid. */
        const val COLUMN = 6
        const val ROW = 8

        /**
         * Each segment is longer than a long press, and those before the pages scroll take less than 10 seconds together: the
         * first picture after as long without one stops all graphics of the Android 17 emulator for a second, and every
         * frame after that waits for one more refresh.
         */
        const val SEGMENT_STEPS = 40

        /** How long the finger stays at the edge, in segments. */
        const val EDGE_SEGMENTS = 9
        const val DRAG_ITERATIONS = 10
    }
}
