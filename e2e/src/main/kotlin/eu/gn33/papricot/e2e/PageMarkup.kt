// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Point
import android.graphics.Rect
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Marks up page 3 of the store screenshots' handbook ("Choosing a site", `tools/store/make_demo_documents.py`) in
 * annotate mode, as a reader would by finger: a highlight across two lines with the text tool, a pen circle around a
 * heading and a note in the margin. The places come from the page's text (`pdftotext -bbox-layout`), as fractions of the
 * page, so that they land on the same words on any screen; they are all in its upper three quarters, which a landscape
 * tablet shows of a page that fills its width.
 */
internal class PageMarkup(private val app: InstalledApp, private val settleMs: Long) {
    private var page = Rect()
    private var shown = Rect()

    /** Marks up the page whose part on screen is [shown], ending with the pen chosen. */
    fun markUp(shown: Rect) {
        page = wholePage(shown)
        this.shown = shown
        chooseTool("viewer_tool_text")
        drag(listOf(page.at(MARK_FROM_X, MARK_FROM_Y), page.at(MARK_TO_X, MARK_TO_Y)))
        chooseTool("viewer_tool_pen")
        drag(circle(page))
        chooseTool("viewer_tool_note")
        val note = page.at(NOTE_X, NOTE_Y)
        app.device.click(note.x, note.y)
        app.find(By.clazz("android.widget.EditText")).text = NOTE
        val add = { By.text(app.string("viewer_note_add")) }
        app.find(add()).click()
        app.device.wait(Until.gone(add().pkg(PACKAGE)), settleMs)
        chooseTool("viewer_tool_pen")
    }

    /**
     * Chooses the annotating tool labeled [label]: the label is on the button's icon, and the button is checked. On a
     * narrow screen the tools scroll sideways, so their bar is scrolled until the tool shows.
     */
    private fun chooseTool(label: String) {
        // Selectors change as they are used (`pkg`), so each look makes its own.
        val selector = { By.desc(app.string(label)) }
        val tool = if (app.shows(selector())) {
            app.find(selector())
        } else {
            // The bar is what scrolls with the chosen tool in it; one tool is always chosen.
            val bar = app.find(By.scrollable(true).hasDescendant(By.checked(true)))
            listOf(Direction.RIGHT, Direction.LEFT).firstNotNullOfOrNull { bar.scrollUntil(it, Until.findObject(selector().pkg(PACKAGE))) }
                ?: error("The tool ${app.string(label)} is not on the bar")
        }
        tool.click()
        check(tool.parent.wait(Until.checked(true), settleMs)) { "The tool ${app.string(label)} was not chosen" }
    }

    /** A finger moving through [points], slowly enough for every point to count. */
    private fun drag(points: List<Point>) {
        check(app.device.swipe(points.toTypedArray(), DRAG_STEPS)) { "Could not drag through $points" }
        app.device.waitForIdle()
    }

    /** A loop around the heading, as a hand draws one: from the upper left, round, and a little past the start. */
    private fun circle(page: Rect): List<Point> =
        (0..CIRCLE_POINTS).map {
            val angle = START_ANGLE + 2 * PI * OVERLAP * it / CIRCLE_POINTS
            page.at(CIRCLE_X + CIRCLE_WIDTH / 2 * cos(angle).toFloat(), CIRCLE_Y + CIRCLE_HEIGHT / 2 * sin(angle).toFloat())
        }

    /**
     * The point [x] and [y] of the way across and down this page, which must be on screen: a touch below it would land on
     * whatever is there, such as a tablet's taskbar.
     */
    private fun Rect.at(x: Float, y: Float): Point {
        val point = Point(left + (width() * x).roundToInt(), top + (height() * y).roundToInt())
        check(shown.contains(point.x, point.y)) { "$x, $y of the page is at $point, outside its part on screen, $shown" }
        return point
    }

    companion object {
        /**
         * The whole page from the part of it on screen, [shown]: its sides and top are on screen once the viewer jumped
         * to it, but it can be taller than the screen, so its height comes from its width (A5, 420 by 595 points).
         */
        private fun wholePage(shown: Rect) = Rect(
            shown.left,
            shown.top,
            shown.right,
            shown.top + (shown.width() * PAGE_HEIGHT / PAGE_WIDTH).roundToInt()
        )

        private const val PACKAGE = "eu.gn33.papricot"
        private const val PAGE_WIDTH = 420f
        private const val PAGE_HEIGHT = 595f

        // From the start of "crop. The best place" to the end of the line below it.
        private const val MARK_FROM_X = 0.107f
        private const val MARK_FROM_Y = 0.320f
        private const val MARK_TO_X = 0.893f
        private const val MARK_TO_Y = 0.347f

        // Around the heading "Soil and drainage".
        private const val CIRCLE_X = 0.239f
        private const val CIRCLE_Y = 0.564f
        private const val CIRCLE_WIDTH = 0.36f
        private const val CIRCLE_HEIGHT = 0.052f
        private const val CIRCLE_POINTS = 32
        private const val START_ANGLE = -0.6 * PI
        private const val OVERLAP = 1.08

        // The right margin beside "Dig a test hole before".
        private const val NOTE_X = 0.925f
        private const val NOTE_Y = 0.612f
        private const val NOTE = "Try this by the shed in spring."
        private const val DRAG_STEPS = 4
    }
}
