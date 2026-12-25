// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.StressDocuments
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * A form of 10,000 fields, one of which is calculated (docs/adr/0056-form-performance.md), opened from Downloads through
 * the system picker and filled in as a reader does: hundreds of fields, page after page, with every field marked, then
 * flung through and saved from the menu. The last field filled in takes no longer than the first ones, the engine that
 * opened the form is the one that saves it, and the app's Java heap holds nothing that grows with the form.
 */
@RunWith(AndroidJUnit4::class)
class LargeFormStressTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val probe = StressProbe(instrumentation)

    /** Where the form is written first: the shell reads it there to copy it on Android 9. */
    private val written = File(checkNotNull(context.externalCacheDir), "stress-form.pdf")
    private var file: DownloadsTestFile? = null

    @After
    fun deleteTheForm() {
        written.delete()
        file?.delete()
    }

    @Test
    fun aFormOfTenThousandFieldsIsFilledInScrolledAndSaved() {
        val fields = StressDocuments.form(written, PAGES)
        assertThat(fields.sumOf { it.size }).isEqualTo(FIELDS)
        val downloaded = DownloadsTestFile(instrumentation, written).also { file = it }
        openFromPicker(downloaded)
        composeRule.onNodeWithText(context.getString(ViewerR.string.viewer_form_notice_action)).performClick()
        composeRule.waitUntilExactlyOneExists(hasContentDescription(context.getString(ViewerR.string.viewer_fill_done)), TIMEOUT_MS)
        val engine = probe.enginePid()
        assertWithMessage("engine process").that(engine).isNotEmpty()
        val heapBefore = probe.usedHeap()

        val times = fill(fields)
        // The fastest of each: other programs on the machine only ever make a fill slower.
        val first = times.take(COMPARED).min()
        val last = times.takeLast(COMPARED).min()
        probe.report("form: fastest of the first fields, us", first)
        probe.report("form: fastest of the last fields, us", last)
        assertWithMessage("microseconds to fill in the fastest of the last fields").that(last).isAtMost(MAX_FILL_US)
        assertWithMessage("microseconds to fill in the fastest of the last fields, against the first").that(last).isAtMost(2 * first)

        repeat(FLINGS) { fling() }
        scrollToTheEnd()
        composeRule.onNodeWithContentDescription(context.getString(ViewerR.string.viewer_fill_done)).performClick()
        save()

        assertWithMessage("engine process, unchanged").that(probe.enginePid()).isEqualTo(engine)
        val heapGrowth = probe.usedHeap() - heapBefore
        probe.report("form: heap growth kB", heapGrowth / KB)
        probe.report("form: engine PSS kB", probe.pss(engine))
        assertWithMessage("Java heap growth, bytes").that(heapGrowth).isAtMost(MAX_HEAP_GROWTH)
        // What was filled in is appended to the form's bytes.
        val end = downloaded.tail(TAIL_BYTES).decodeToString()
        for (value in listOf(0, times.lastIndex)) assertWithMessage("value of field $value in the file").that(end).contains(valueOf(value))
        val total = (0 until FILLED_ON_PAGE).sumOf { FIRST_VALUE + it }
        assertWithMessage("the first page's total in the file").that(end).contains("$total")
    }

    /** Fills in the first fields of page after page, and returns how long each took, in microseconds. */
    private fun fill(fields: List<List<Int>>): List<Long> {
        val file = (ViewModelProvider(composeRule.activity)[ViewerViewModel::class.java].state.value as ViewerUiState.Showing).document.file
        var filled = 0
        return fields.take(PAGES_FILLED).flatMapIndexed { page, numbers ->
            numbers.take(FILLED_ON_PAGE).map { number ->
                val edit = DocumentEdit.FillField(PageIndex(page), WidgetId(number), valueOf(filled++))
                val started = System.nanoTime()
                runBlocking(Dispatchers.Main) { file.edit(edit) }
                (System.nanoTime() - started) / NANOS_PER_MICRO
            }
        }
    }

    private fun valueOf(index: Int) = "${FIRST_VALUE + index}"

    private fun fling() {
        val height = device.displayHeight
        val x = device.displayWidth / 2
        device.swipe(x, height * 3 / 4, x, height / 4, FLING_STEPS)
        composeRule.waitForIdle()
    }

    /**
     * To the end, where every field is clear of the bar to go through them. Wherever a fling ends, a row of fields may lie
     * behind that bar, with only their outer edges left to tap, which accessibility checks rightly find too narrow.
     */
    private fun scrollToTheEnd() {
        composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).fetchSemanticsNode().let { canvas ->
            composeRule.runOnIdle { canvas.config[SemanticsActions.ScrollBy].action?.invoke(0f, Float.MAX_VALUE) }
        }
        val lastPage = context.getString(ViewerR.string.viewer_page_of, PAGES, PAGES)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(lastPage), TIMEOUT_MS)
    }

    private fun openFromPicker(downloaded: DownloadsTestFile) {
        composeRule.onNodeWithText(context.getString(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(downloaded.name)
        val pageLabel = context.getString(ViewerR.string.viewer_page_of, 1, PAGES)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageLabel), TIMEOUT_MS)
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(ViewerR.string.viewer_form_notice_action)), TIMEOUT_MS)
    }

    private fun save() {
        // The bars hid as the pages moved; a tap in the middle shows them.
        val moreOptions = context.getString(ViewerR.string.viewer_more_options)
        composeRule.waitForIdle()
        if (composeRule.onAllNodesWithContentDescription(moreOptions).fetchSemanticsNodes().isEmpty()) {
            device.click(device.displayWidth / 2, device.displayHeight / 2)
        }
        composeRule.waitUntilExactlyOneExists(hasContentDescription(moreOptions), TIMEOUT_MS)
        composeRule.onNodeWithContentDescription(moreOptions).performClick()
        composeRule.onNodeWithText(context.getString(ViewerR.string.viewer_save)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(ViewerR.string.viewer_saved)), TIMEOUT_MS)
    }

    private companion object {
        const val FIRST_VALUE = 123_000
        const val PAGES = 200
        const val FIELDS = 10_000
        const val PAGES_FILLED = 30
        const val FILLED_ON_PAGE = 10
        const val COMPARED = 50
        const val FLINGS = 5
        const val FLING_STEPS = 4
        const val TAIL_BYTES = 4 shl 20
        const val KB = 1024L
        const val NANOS_PER_MICRO = 1_000

        /**
         * From the app to the engine and back, in a debug build, where Android checks every call into native code;
         * `FormBenchmark` measures what a reader's phone does.
         */
        const val MAX_FILL_US = 200_000L

        /** What may stay on the heap: far less than anything that grows with the form would take. */
        const val MAX_HEAP_GROWTH = 16L * 1024 * 1024
        const val TIMEOUT_MS = 60_000L
    }
}
