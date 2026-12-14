// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Annotations drawn in annotate mode (docs/adr/0038-annotate-mode.md) and never saved come back after Android stopped
 * the app's process in the background (docs/adr/0037-unsaved-edits.md): the reader draws with the pen and the highlighter
 * on an empty page, leaves the app, its process is killed from outside, and the next open offers the strokes back.
 */
@RunWith(AndroidJUnit4::class)
class AnnotationsKeptEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation, PageLabelsDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun strokesDrawnAndNotSavedAreRestoredAfterTheProcessWasKilled() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(pageOne()))
        app.find(By.desc(app.string("viewer_annotate"))).click()
        app.find(By.desc(app.string("viewer_annotate_done")))
        app.device.waitForIdle()

        val page = app.find(By.desc(pageOne())).visibleBounds
        val pen = strokeAt(page, PEN_ROW)
        val highlighter = strokeAt(page, HIGHLIGHTER_ROW)
        check(!app.screenshot().hasColorAround(pen, PEN)) { "The page has the pen's color before anything was drawn" }

        draw(pen)
        // The label is on the button's icon; the button holds it and is checked once the tool is chosen.
        val tool = app.find(By.desc(app.string("viewer_tool_highlighter")))
        tool.click()
        check(tool.parent.wait(Until.checked(true), CHOICE_TIMEOUT_MS)) { "The highlighter was not chosen" }
        draw(highlighter)
        app.find(By.desc(app.string("viewer_undo")).enabled(true))
        checkDrawn(pen, highlighter)
        val firstOpen = app.screenshot()

        app.leaveAndKill()
        app.resume()
        app.find(By.text(app.string("viewer_restore_title")))
        app.find(By.text(app.string("viewer_restore"))).click()
        app.find(By.desc(pageOne()))
        app.device.waitForIdle()

        // The page is where it was, with both strokes on it, still unsaved: leaving asks whether to save them.
        check(app.find(By.desc(pageOne())).visibleBounds == page) { "The page moved" }
        checkDrawn(pen, highlighter)
        val restored = app.screenshot()
        check(restored.getPixel(pen.centerX(), pen.centerY()) == firstOpen.getPixel(pen.centerX(), pen.centerY())) {
            "The pen's stroke is drawn differently after it was restored"
        }
        // Annotate mode is on again as it was left; Back leaves it first, then the document.
        app.find(By.desc(app.string("viewer_annotate_done")))
        app.device.pressBack()
        app.find(By.desc(app.string("viewer_annotate")))
        app.device.pressBack()
        app.find(By.text(app.string("viewer_unsaved_title", file.name)))
        app.find(By.text(app.string("viewer_unsaved_discard"))).click()
        app.find(By.text(app.string("home_open_pdf")))
    }

    /** A level line across the middle half of [page], [row] of the way down it. */
    private fun strokeAt(page: Rect, row: Float): Rect {
        val y = page.top + (page.height() * row).toInt()
        val margin = page.width() / MARGINS
        return Rect(page.left + margin, y, page.right - margin, y)
    }

    /** A finger drawing along [line], slowly enough for every point to count. */
    private fun draw(line: Rect) {
        check(app.device.swipe(line.left, line.top, line.right, line.bottom, SWIPE_STEPS)) { "The stroke could not be drawn" }
        app.device.waitForIdle()
    }

    private fun checkDrawn(pen: Rect, highlighter: Rect) {
        val screen = app.screenshot()
        check(screen.hasColorAround(pen, PEN)) { "The pen's stroke is not on the page: ${screen.colorsAround(pen)}" }
        check(screen.hasColorAround(highlighter, HIGHLIGHTED)) {
            "The highlighter's stroke is not on the page: ${screen.colorsAround(highlighter)}"
        }
    }

    private fun Bitmap.colorsAround(line: Rect): String =
        (-SEARCH_PX..SEARCH_PX).joinToString { offset -> "#%06X".format(getPixel(line.centerX(), line.centerY() + offset) and RGB) }

    /** Whether the middle of [line] has a pixel close to [color] just above or below it. */
    private fun Bitmap.hasColorAround(line: Rect, color: Int): Boolean =
        (-SEARCH_PX..SEARCH_PX).any { offset -> getPixel(line.centerX(), line.centerY() + offset).isCloseTo(color) }

    private fun Int.isCloseTo(color: Int) =
        abs(Color.red(this) - Color.red(color)) <= TOLERANCE &&
            abs(Color.green(this) - Color.green(color)) <= TOLERANCE &&
            abs(Color.blue(this) - Color.blue(color)) <= TOLERANCE

    private fun pageOne() = app.string("viewer_page_of", 1, PageLabelsDocument.LABELS.size)

    private companion object {
        const val PEN_ROW = 0.35f
        const val HIGHLIGHTER_ROW = 0.65f
        const val SWIPE_STEPS = 40
        const val SEARCH_PX = 3
        const val TOLERANCE = 24
        const val RGB = 0xFFFFFF
        const val CHOICE_TIMEOUT_MS = 5_000L

        /** The stroke leaves a quarter of the page's width on each side. */
        const val MARGINS = 4

        /** The pen's shipped color. */
        val PEN = Color.rgb(0x15, 0x65, 0xC0)

        /** The highlighter's shipped yellow at half opacity on white paper. */
        val HIGHLIGHTED = Color.rgb(0xFF, 0xF5, 0x9D)
    }
}
