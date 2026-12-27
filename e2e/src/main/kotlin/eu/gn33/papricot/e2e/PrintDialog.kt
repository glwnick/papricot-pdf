// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/** Android's own print dialog, once an app opened it on [device]. */
internal class PrintDialog(private val device: UiDevice) {
    /** Prints to the test printer ([TestPrintService]): all pages, or the pages in [range]. */
    fun print(range: String?) {
        choosePrinter()
        if (range != null) choosePages(range)
        // The print button shows once the preview is ready.
        click(spooler("print_button"))
        // Before the first job to a print service, the print dialog asks whether to use it (seen on Android 9).
        device.wait(Until.findObject(By.res("android", "button1").pkg(SPOOLER)), SHORT_TIMEOUT_MS)?.click()
    }

    private fun choosePrinter() {
        click(spooler("destination_spinner"))
        // The list changes as printers are found, so an entry may go stale before it is tapped.
        if (device.wait(Until.hasObject(By.text(TestPrintService.PRINTER_NAME)), SHORT_TIMEOUT_MS)) {
            click(By.text(TestPrintService.PRINTER_NAME))
        } else {
            // A printer not used before may be only under all printers.
            click(By.text(Pattern.compile("All printers.*")))
            click(By.text(TestPrintService.PRINTER_NAME))
        }
        find(By.text(TestPrintService.PRINTER_NAME).res(SPOOLER, "title"))
    }

    private fun choosePages(range: String) {
        // The options are folded under the summary until it is opened.
        if (!device.hasObject(spooler("range_options_spinner"))) find(spooler("expand_collapse_handle")).click()
        click(spooler("range_options_spinner"))
        click(By.text(Pattern.compile("Range of \\d+")))
        find(spooler("page_range_edittext")).text = range
        // The keyboard may be up; the print button stays above it, so nothing presses Back, which could close the dialog.
    }

    private fun spooler(id: String): BySelector = By.res(SPOOLER, id)

    /** Taps what [selector] finds, finding it again if it changed before the tap. */
    private fun click(selector: BySelector) {
        repeat(STALE_ATTEMPTS - 1) {
            try {
                return find(selector).click()
            } catch (expected: StaleObjectException) {
                device.waitForIdle()
            }
        }
        find(selector).click()
    }

    private fun find(selector: BySelector): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), TIMEOUT_MS)) { "Not shown: $selector" }

    private companion object {
        const val SPOOLER = "com.android.printspooler"
        const val TIMEOUT_MS = 20_000L
        const val SHORT_TIMEOUT_MS = 3_000L
        const val STALE_ATTEMPTS = 5
    }
}
