// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.engine.StressDocuments
import eu.gn33.papricot.feature.viewer.ANNOTATIONS_AUTHOR_FILTER_TAG
import eu.gn33.papricot.feature.viewer.ANNOTATIONS_TYPE_FILTER_TAG
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import org.junit.After
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * The annotation list in the real app and engine (docs/adr/0045-annotation-list.md): a file from the corpus full of
 * another app's annotations listed whole and filtered, and a document with thousands of annotations listed from the
 * reader's page at once and then whole, while the pages on screen stay drawn.
 */
@RunWith(AndroidJUnit4::class)
class AnnotationListEndToEndTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val file = File(context.cacheDir, "annotated.pdf")

    @After
    fun deleteTheDocument() {
        val _ = file.delete()
    }

    @Test
    fun aCorpusFileFullOfAnotherAppsAnnotationsIsListedWholeAndFiltered() {
        val corpus = File("/data/local/tmp/papricot-corpus", CORPUS_FILE)
        if (!corpus.canRead()) fail("No $corpus; run tools/corpus/push.sh first")
        corpus.copyTo(file, overwrite = true)
        open(CORPUS_PAGES) {
            openList()
            waitFor(By.text(count(ViewerR.plurals.viewer_annotations_count, CORPUS_ANNOTATIONS)), LIST_TIMEOUT_MS)
            choose(ANNOTATIONS_TYPE_FILTER_TAG, string(ViewerR.string.viewer_kind_text_box))
            waitFor(By.text(shown(CORPUS_TEXT_BOXES, CORPUS_ANNOTATIONS)))
            choose(ANNOTATIONS_TYPE_FILTER_TAG, string(ViewerR.string.viewer_kind_attachment))
            waitFor(By.text(shown(CORPUS_ANNOTATIONS - CORPUS_TEXT_BOXES, CORPUS_ANNOTATIONS)))
        }
    }

    @Test
    fun thousandsOfAnnotationsAreListedFromTheReadersPageWhileThePagesStayDrawn() {
        StressDocuments.annotated(file, STRESS_PAGES, PER_PAGE, AUTHORS)
        open(STRESS_PAGES) {
            goToPage(READER_PAGE)
            openList()
            // The reader's page is read first.
            waitFor(By.text("Annotation 1 on page $READER_PAGE"), TIMEOUT_MS)
            while (!device.hasObject(By.text(count(ViewerR.plurals.viewer_annotations_count, STRESS_PAGES * PER_PAGE)))) {
                assertWithMessage("the page on screen drawn while the list is read").that(isViewComplete()).isTrue()
                assertWithMessage("the list read within $LIST_TIMEOUT_MS ms").that(System.currentTimeMillis()).isLessThan(deadline)
                Thread.sleep(POLL_MS)
            }
            choose(ANNOTATIONS_AUTHOR_FILTER_TAG, AUTHORS[1])
            waitFor(By.text(shown(STRESS_PAGES * PER_PAGE / AUTHORS.size, STRESS_PAGES * PER_PAGE)))
        }
    }

    /** The open document, with when the list must be read by. */
    private inner class Reading(val scenario: ActivityScenario<MainActivity>) {
        val deadline = System.currentTimeMillis() + LIST_TIMEOUT_MS

        fun isViewComplete(): Boolean {
            var complete = false
            scenario.onActivity { activity ->
                val state = ViewModelProvider(activity)[ViewerViewModel::class.java].state.value
                complete = (state as? ViewerUiState.Showing)?.document?.renderer?.isViewComplete == true
            }
            return complete
        }
    }

    private fun open(pages: Int, block: Reading.() -> Unit) {
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/pdf")
        ActivityScenario.launch<MainActivity>(request.setClass(context, MainActivity::class.java)).use { scenario ->
            waitFor(By.desc(context.getString(ViewerR.string.viewer_page_of, 1, pages)), OPEN_TIMEOUT_MS)
            Reading(scenario).block()
        }
    }

    private fun showBars() {
        // The bars hide while reading; a tap in the middle shows them.
        if (!device.hasObject(By.desc(string(ViewerR.string.viewer_more_options)))) {
            device.click(device.displayWidth / 2, device.displayHeight / 2)
        }
    }

    private fun openList() {
        showBars()
        waitFor(By.desc(string(ViewerR.string.viewer_more_options))).click()
        waitFor(By.text(string(ViewerR.string.viewer_annotations))).click()
    }

    private fun goToPage(page: Int) {
        showBars()
        waitFor(By.desc(string(ViewerR.string.viewer_more_options))).click()
        waitFor(By.text(string(ViewerR.string.viewer_go_to_page_menu))).click()
        waitFor(By.clazz("android.widget.EditText")).text = page.toString()
        waitFor(By.text(string(ViewerR.string.viewer_go)).enabled(true)).click()
        waitFor(By.desc(context.getString(ViewerR.string.viewer_page_of, page, STRESS_PAGES)), OPEN_TIMEOUT_MS)
    }

    /** Chooses [value] in the menu of the filter [tag]. */
    private fun choose(tag: String, value: String) {
        waitFor(By.res(tag)).click()
        waitFor(By.text(value)).click()
    }

    private fun string(id: Int) = context.getString(id)

    private fun count(id: Int, quantity: Int) = context.resources.getQuantityString(id, quantity, quantity)

    private fun shown(shown: Int, all: Int) =
        context.resources.getQuantityString(ViewerR.plurals.viewer_annotations_shown, all, shown, all)

    private fun waitFor(selector: BySelector, timeout: Long = TIMEOUT_MS): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), timeout)) { "Not found within $timeout ms: $selector" }

    private companion object {
        /** qpdf's test of copying annotations: 64 text boxes and 16 attachments on 16 pages. */
        const val CORPUS_FILE = "qpdf/qpdf/overlay-copy-annotations.pdf"
        const val CORPUS_PAGES = 16
        const val CORPUS_ANNOTATIONS = 80
        const val CORPUS_TEXT_BOXES = 64

        const val STRESS_PAGES = 500
        const val PER_PAGE = 10
        val AUTHORS = listOf("Ana", "Ben", "Chen", "Dina", "Eli")
        const val READER_PAGE = 250

        const val TIMEOUT_MS = 10_000L
        const val OPEN_TIMEOUT_MS = 30_000L

        /** Generous for Android 9's emulator; the reading itself is not what this measures. */
        const val LIST_TIMEOUT_MS = 120_000L
        const val POLL_MS = 100L
    }
}
