// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Undo and redo in the viewer (docs/adr/0048-editing-performance.md): each iteration opens the text document, starts
 * annotate mode and draws a stroke across the first page (not measured), then takes it back and makes it again a few
 * times with the bar's buttons, as a reader trying a change would. Measured: the frames drawn meanwhile, and the app's
 * trace section from each step's result to the page drawn again ("Papricot.editRedrawn"), which must fit in a frame.
 */
@RunWith(AndroidJUnit4::class)
class UndoBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun undoAndRedo() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(
            FrameTimingMetric(),
            TraceSectionMetric(SECTION, TraceSectionMetric.Mode.Average, label = "editRedrawn", targetPackageOnly = true),
            TraceSectionMetric(SECTION, TraceSectionMetric.Mode.Max, label = "editRedrawn", targetPackageOnly = true),
        ),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Text)
            device.waitFor(By.res(ANNOTATE_BUTTON_ID)).click()
            device.waitFor(By.res(ANNOTATE_TOP_BAR_ID))
            device.drawStroke(STROKE_FROM_TOP)
            device.waitFor(By.desc(UNDO).enabled(true))
            device.waitForIdle()
        },
    ) {
        repeat(STEPS_TAKEN) {
            device.waitFor(By.desc(UNDO).enabled(true)).click()
            device.waitFor(By.desc(REDO).enabled(true)).click()
            device.waitFor(By.desc(UNDO).enabled(true))
        }
        device.waitForIdle()
    }

    private companion object {
        const val SECTION = "Papricot.editRedrawn"
        const val ANNOTATE_BUTTON_ID = "annotate_button"
        const val ANNOTATE_TOP_BAR_ID = "annotate_top_bar"
        const val UNDO = "Undo"
        const val REDO = "Redo"
        const val STROKE_FROM_TOP = 0.3f
        const val STEPS_TAKEN = 4
    }
}
