// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Point
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Uses the tools on the made-up documents of the store screenshots (`tools/store/make_demo_documents.py`), each open in the
 * viewer with its bars showing, as a user would, up to what the picture shows.
 */
internal class ToolScenes(private val app: InstalledApp, private val settleMs: Long) {
    /** Organizes the pages of a document, of which it has [count], with [chosen] selected. */
    fun choosePages(chosen: List<Int>, count: Int) {
        app.find(By.desc(app.string("viewer_organize"))).click()
        app.find(By.desc(app.string("viewer_organize_done")))
        settle()
        for (page in chosen) app.find(By.desc(app.string("viewer_page_of", page, count))).click()
    }

    /** Signs a form, filled in already, by hand. */
    fun sign() {
        app.find(By.text(app.string("viewer_form_notice_action"))).click()
        val field = app.string("viewer_fill_described", "Signature", app.string("viewer_fill_kind_signature"))
        settle()
        // On a wide screen the page goes on below it, and the signature with it.
        if (app.find(By.desc(field)).visibleBounds.bottom > app.device.displayHeight * IN_VIEW) {
            app.swipeUp()
            settle()
        }
        app.findStill(field).click()
        app.find(By.text(app.string("sign_new_title"))).click()
        app.find(By.desc(app.string("sign_ink_blue"))).click()
        settle()
        val pad = app.find(By.desc(app.string("sign_pad"))).visibleBounds
        val written = signature(Point(pad.centerX(), pad.centerY()), size = pad.height() * SIGNATURE_SIZE)
        check(app.device.swipe(written, DRAW_STEPS)) { "Could not draw the signature" }
        app.find(By.text(app.string("sign_use")).enabled(true)).click()
        app.find(By.desc(app.string("viewer_selection_delete")))
    }

    /** What a pen does writing a name in one go around [middle]: a tall loop, smaller and smaller ones after it. */
    private fun signature(middle: Point, size: Float): Array<Point> = Array(SIGNATURE_POINTS) {
        val done = it / (SIGNATURE_POINTS - 1f)
        val turn = done * SIGNATURE_LOOPS * 2 * PI
        val height = size * (1 - done) * (1 - done / 2)
        val across = size * SIGNATURE_WIDTH * (done - 1f / 2)
        Point(
            (middle.x + across - height * LOOP_WIDTH * sin(turn)).roundToInt(),
            (middle.y - height * LOOP_HEIGHT * cos(turn)).roundToInt(),
        )
    }

    /** Blacks out the email addresses and phone numbers of a letter, whose tools are listed, and marks [name] in it. */
    fun redact(name: String) {
        app.scrolledTo(By.text(app.string("ui_tool_redact"))).click()
        for (pattern in listOf("viewer_redact_find_emails", "viewer_redact_find_phones")) {
            openFinder()
            app.find(By.text(app.string(pattern))).click()
            markFound()
        }
        clickOnceEnabled("viewer_redact_apply")
        app.find(By.text(app.string("viewer_redact_apply_title")))
        clickOnceEnabled("viewer_redact_apply")
        val applied = { By.text(app.string("viewer_redact_applied")) }
        app.find(applied())
        openFinder()
        app.find(By.clazz("android.widget.EditText")).text = name
        markFound()
        app.device.wait(Until.gone(applied().pkg(PACKAGE)), MESSAGE_MS)
    }

    private fun openFinder() {
        app.findStill(app.string("viewer_redact_more")).click()
        app.find(By.text(app.string("viewer_redact_find_menu"))).click()
    }

    private fun markFound() {
        clickOnceEnabled("viewer_redact_mark_button")
        app.device.wait(Until.gone(By.text(app.string("viewer_redact_find_title")).pkg(PACKAGE)), settleMs)
        settle()
    }

    /** Its text counts as enabled while the button is not. */
    private fun clickOnceEnabled(name: String) = app.find(By.enabled(true).hasChild(By.text(app.string(name)))).click()

    private fun settle() {
        app.device.waitForIdle()
        Thread.sleep(settleMs)
    }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"

        /** How far down the screen something can reach and still be wholly in view, as a share of its height. */
        const val IN_VIEW = 0.9f
        const val SIGNATURE_POINTS = 90
        const val SIGNATURE_LOOPS = 5

        /** The height of the signature's first loop, as a share of the pad's. */
        const val SIGNATURE_SIZE = 0.35f
        const val SIGNATURE_WIDTH = 3
        const val LOOP_WIDTH = 0.35
        const val LOOP_HEIGHT = 0.6
        const val DRAW_STEPS = 2
        const val MESSAGE_MS = 12_000L
    }
}
