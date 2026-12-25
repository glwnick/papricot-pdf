// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.Matrix
import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.gn33.papricot.feature.viewer.canvas.InkLayer
import eu.gn33.papricot.feature.viewer.canvas.InkOverlay
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.brushOf
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The pages may leave the screen while a stroke is being drawn, on a thread of its own (docs/adr/0040-ink.md). */
@RunWith(AndroidJUnit4::class)
class InkLeavingTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun leavingWhileAStrokeIsDrawnNeverStopsTheApp() {
        val layer = InkLayer()
        var shown by mutableStateOf(true)
        composeRule.setContent { Box(Modifier.fillMaxSize()) { if (shown) InkOverlay(layer) } }
        repeat(TIMES) { time ->
            composeRule.runOnIdle { shown = true }
            composeRule.waitForIdle()
            // The view gets ready to draw a moment after it is shown.
            SystemClock.sleep(READY_MS)
            composeRule.runOnUiThread { drawLines(layer) }
            // As far into the drawing as a frame is long, a little further each time.
            SystemClock.sleep(time % FRAME_MS)
            composeRule.runOnUiThread { shown = false }
            composeRule.waitForIdle()
        }
    }

    private fun drawLines(layer: InkLayer) {
        val brush = brushOf(StrokeStyle(color = 0, width = WIDTH, opacity = 1f, followsPressure = true), 1f, null)
        val id = checkNotNull(layer.start(input(0), brush, Matrix()) {}) { "The view is shown" }
        for (step in 1..STEPS) layer.add(id, MutableStrokeInputBatch().apply { add(input(step)) })
    }

    private fun input(step: Int) = StrokeInput().apply { update(STEP * step, STEP * (step % 2), step * EVENT_GAP_MS, InputToolType.TOUCH) }

    private companion object {
        const val TIMES = 60
        const val READY_MS = 120L
        const val FRAME_MS = 16L
        const val STEPS = 100
        const val EVENT_GAP_MS = 4L
        const val STEP = 8f
        const val WIDTH = 6f
    }
}
