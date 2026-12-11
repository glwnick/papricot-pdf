// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Records the app's Baseline Profile (docs/adr/0010-startup.md): the code a user runs first, so Android compiles it
 * ahead of time at install instead of interpreting it. Runs only in the `profiling` variant, against the app built
 * without R8; `scripts/update-baseline-profile.sh` runs it and stores the result in the app.
 *
 * The journey: start the app, open a long text document and a scan from another app, read by flinging, zoom in and
 * out, use the reader's tools (go to a page, search, the thumbnails, a bookmark, select text), open another document
 * while the app runs, then start the app again to see both on home's recent documents.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startAndRead() = rule.collect(packageName = TARGET_PACKAGE) {
        pressHome()
        startActivityAndWait()
        openDocument(BenchmarkDocument.Text)
        repeat(FLINGS) { canvas().fling(Direction.DOWN) }
        canvas().fling(Direction.UP)
        // Zoom in, so sharp tiles are rendered, and back out.
        canvas().pinchOpen(PINCH_PERCENT)
        device.waitForIdle()
        canvas().pinchClose(PINCH_PERCENT)
        device.waitForIdle()
        useTheReadersTools()
        openDocument(BenchmarkDocument.Scan)
        device.waitForIdle()
        pressHome()
        startActivityAndWait()
        check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).text(BenchmarkDocument.Text.fileName)), RECENTS_TIMEOUT_MS)) {
            "Home does not list the documents just opened"
        }
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.useTheReadersTools() {
        showBars()
        device.goToPage(GO_TO_PAGE)
        showBars()
        device.waitFor(By.desc("Search")).click()
        device.waitFor(By.clazz("android.widget.EditText")).text = SEARCHED
        check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).desc(Pattern.compile("Match .*"))), TIMEOUT_MS)) {
            "Nothing was found within $TIMEOUT_MS ms"
        }
        device.waitFor(By.desc("Next match")).click()
        device.waitForIdle()
        device.waitFor(By.desc("Close search")).click()
        showBars()
        device.waitFor(By.desc("More options")).click()
        device.waitFor(By.text("Page thumbnails")).click()
        device.waitForIdle()
        device.pressBack()
        showBars()
        device.waitFor(By.desc("Bookmark this page")).click()
        device.waitForIdle()
        // A long press on the text selects a word and shows the selection's menu.
        canvas().longClick()
        device.waitForIdle()
        device.pressBack()
        device.waitForIdle()
    }

    /** Shows the bars, which hide while the reader scrolls, with a tap on the page. */
    private fun MacrobenchmarkScope.showBars() {
        if (device.wait(Until.hasObject(By.desc("More options")), BARS_TIMEOUT_MS)) return
        canvas().click()
        device.waitFor(By.desc("More options"))
    }

    /**
     * The document canvas as it is now, found again for each gesture: the accessibility node of an earlier search goes
     * stale when the tree is built again as the pages move (seen once in five recordings, 2026-12-08).
     */
    private fun MacrobenchmarkScope.canvas(): UiObject2 =
        checkNotNull(device.findObject(By.res(CANVAS_ID))) { "The document canvas is not on screen" }.apply {
            setGestureMargin(device.displayWidth / GESTURE_MARGIN_FRACTION)
        }

    private companion object {
        const val CANVAS_ID = "document_canvas"
        const val FLINGS = 2
        const val GESTURE_MARGIN_FRACTION = 5
        const val PINCH_PERCENT = 0.6f
        const val RECENTS_TIMEOUT_MS = 5_000L
        const val BARS_TIMEOUT_MS = 1_000L
        const val GO_TO_PAGE = 500

        /** A word on most pages of the text document, as in the search benchmark. */
        const val SEARCHED = "image"
    }
}
