// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import android.graphics.Point
import android.os.SystemClock
import android.view.KeyEvent
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Filling in a form (docs/adr/0050-fill-mode.md, docs/adr/0056-form-performance.md). Each iteration opens the form and
 * starts filling it in, which is not measured.
 */
@RunWith(AndroidJUnit4::class)
class FillBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private val configurator = Configurator.getInstance()
    private val idleTimeout = configurator.waitForIdleTimeout

    /** The caret of an open field blinks, so the app is never idle: UI Automator would wait 10 s for it before each step. */
    @Before
    fun waitLessForIdle() {
        configurator.waitForIdleTimeout = IDLE_TIMEOUT_MS
    }

    @After
    fun waitForIdleAgain() {
        configurator.waitForIdleTimeout = idleTimeout
    }

    /**
     * The frames drawn while a keyboard types a line, key by key, into a text field of a page with 60 of them: each
     * character must be on screen within a frame.
     */
    @Test
    fun typeIntoField() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            startFilling(BenchmarkDocument.Form)
            openField("Line 1, text field")
        },
    ) {
        for (key in TYPED) {
            device.pressKeyCode(key)
        }
        device.waitForIdle()
    }

    /** Fields filled in one after the other with the Next button, in a form of 6,000. */
    @Test
    fun fillFieldsOfLargeForm() = fillFields(BenchmarkDocument.LargeForm, first = "Line 1, text field")

    /** The same where 105 scripts calculate the amounts and totals for each number. */
    @Test
    fun fillFieldsWithCalculations() = fillFields(BenchmarkDocument.Expenses, first = "Quantity 1, text field")

    /**
     * Types a number into each of a few fields, going on with the Next button: measured from leaving a field to its page
     * drawn with the new values ("Papricot.fieldFilled"), and the frames drawn meanwhile. At a set pace, as Android 17
     * tells UI Automator of each new text only after 2 s; what is on screen is checked once, at the end.
     */
    @OptIn(ExperimentalMetricApi::class)
    private fun fillFields(document: BenchmarkDocument, first: String) {
        var next = Point()
        rule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(
                FrameTimingMetric(),
                TraceSectionMetric(SECTION, TraceSectionMetric.Mode.Average, label = "fieldFilled", targetPackageOnly = true),
                TraceSectionMetric(SECTION, TraceSectionMetric.Mode.Max, label = "fieldFilled", targetPackageOnly = true),
            ),
            compilationMode = USER_COMPILATION,
            startupMode = StartupMode.WARM,
            iterations = FEWER_ITERATIONS,
            setupBlock = {
                startFilling(document)
                openField(first)
                next = stillCenterOf(By.desc(NEXT))
            },
        ) {
            repeat(FIELDS_FILLED) {
                device.pressKeyCode(KeyEvent.KEYCODE_7)
                SystemClock.sleep(KEY_MS)
                device.click(next.x, next.y)
                SystemClock.sleep(FILL_MS)
            }
            // The field gone to is empty.
            device.waitFor(By.res(EDITOR_ID).text(""))
        }
    }

    /** Flinging through the form of 6,000 fields with every field marked. */
    @Test
    fun flingThroughMarkedFields() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(FrameTimingMetric()),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = FEWER_ITERATIONS,
        setupBlock = {
            startFilling(BenchmarkDocument.LargeForm)
            device.waitForIdle()
        },
    ) {
        repeat(FLINGS_DOWN) { fling(down = true) }
        fling(down = false)
    }

    private fun MacrobenchmarkScope.startFilling(document: BenchmarkDocument) {
        pressHome()
        openDocument(document)
        device.waitFor(By.res(FILL_BUTTON_ID)).click()
        device.waitFor(By.res(FILL_TOP_BAR_ID))
    }

    /** Opens the field [name], as TalkBack names it: by its label and kind. */
    private fun MacrobenchmarkScope.openField(name: String) {
        device.waitFor(By.desc(name)).click()
        device.waitFor(By.res(EDITOR_ID).focused(true))
        device.waitForIdle()
    }

    /** The middle of what [selector] finds once it stands still: the bar with the Next button moves up with the keyboard. */
    private fun MacrobenchmarkScope.stillCenterOf(selector: BySelector): Point {
        var center = device.waitFor(selector).visibleCenter
        var stillSince = SystemClock.uptimeMillis()
        val deadline = stillSince + TIMEOUT_MS
        while (SystemClock.uptimeMillis() - stillSince < STILL_MS) {
            check(SystemClock.uptimeMillis() < deadline) { "$selector does not come to rest" }
            SystemClock.sleep(STILL_STEP_MS)
            val now = device.waitFor(selector).visibleCenter
            if (now != center) {
                center = now
                stillSince = SystemClock.uptimeMillis()
            }
        }
        return center
    }

    /**
     * Flings the pages between the bars, and lets them come to rest. A plain swipe, as UI Automator's own fling waits 5 s
     * for a scroll event that the pages do not send.
     */
    private fun MacrobenchmarkScope.fling(down: Boolean) {
        val x = device.displayWidth / 2
        val high = device.displayHeight / FLING_MARGIN
        val low = device.displayHeight - high
        if (down) device.swipe(x, low, x, high, FLING_STEPS) else device.swipe(x, high, x, low, FLING_STEPS)
        SystemClock.sleep(FLING_MS)
    }

    private companion object {
        /** The fill button's, bar's and open field's test tags, which the app exposes as resource ids. */
        const val FILL_BUTTON_ID = "fill_button"
        const val FILL_TOP_BAR_ID = "fill_top_bar"
        const val EDITOR_ID = "form_field_editor"
        const val NEXT = "Next field"
        const val SECTION = "Papricot.fieldFilled"
        const val FIELDS_FILLED = 4
        const val IDLE_TIMEOUT_MS = 100L
        const val FLINGS_DOWN = 3

        /** How long the Next button keeps its place before it counts as standing still, and how often that is looked at. */
        const val STILL_MS = 500L
        const val STILL_STEP_MS = 50L

        /** Between a key and the Next button, and until the next field is typed into: several times what a fill takes. */
        const val KEY_MS = 200L
        const val FILL_MS = 600L

        /** Each iteration fills in several fields, or has hundreds of frames, so fewer keep the results steady. */
        const val FEWER_ITERATIONS = 10
        const val FLING_STEPS = 10

        /** Flings go from a quarter of the screen to three quarters, clear of the bars. */
        const val FLING_MARGIN = 4
        const val FLING_MS = 1_500L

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
