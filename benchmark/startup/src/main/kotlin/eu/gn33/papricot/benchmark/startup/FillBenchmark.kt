// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import android.view.KeyEvent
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
 * Filling in a form (docs/adr/0050-fill-mode.md): the frames drawn while a keyboard types into a text field of a page
 * with 60 of them, each character of which must be on screen within a frame. Each iteration opens the form, starts
 * filling in and opens its first field (not measured), then types a line into it key by key.
 */
@RunWith(AndroidJUnit4::class)
class FillBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun typeIntoField() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Form)
            device.waitFor(By.res(FILL_BUTTON_ID)).click()
            device.waitFor(By.res(FILL_TOP_BAR_ID))
            device.waitFor(By.desc(FIELD)).click()
            device.waitFor(By.res(EDITOR_ID).focused(true))
            device.waitForIdle()
        },
    ) {
        for (key in TYPED) {
            device.pressKeyCode(key)
        }
        device.waitForIdle()
    }

    private companion object {
        /** The fill button's, bar's and open field's test tags, which the app exposes as resource ids. */
        const val FILL_BUTTON_ID = "fill_button"
        const val FILL_TOP_BAR_ID = "fill_top_bar"
        const val EDITOR_ID = "form_field_editor"

        /** The first field of the first page, as TalkBack names it: its label and kind. */
        const val FIELD = "Line 1, text field"

        /** "Dana Levi, 12 Main Street", key by key, as a hardware keyboard or a keyboard app's key presses send it. */
        val TYPED = "DANA LEVI 12 MAIN STREET".map { character ->
            when (character) {
                ' ' -> KeyEvent.KEYCODE_SPACE
                in '0'..'9' -> KeyEvent.KEYCODE_0 + (character - '0')
                else -> KeyEvent.KEYCODE_A + (character - 'A')
            }
        }
    }
}
