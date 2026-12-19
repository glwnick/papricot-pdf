// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.device

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until

/**
 * The system file picker (DocumentsUI) as a user sees it, once an app has opened it: [pick] finds a file in Recent or
 * else in the Downloads root, and chooses it.
 */
class SystemPicker(private val device: UiDevice) {
    fun pick(name: String) {
        checkNotNull(device.wait(Until.findObject(By.pkg(DOCUMENTS_UI_PACKAGE_PATTERN).depth(0)), PICKER_TIMEOUT_MS)) {
            "The system picker did not open"
        }
        if (!click(By.text(name), SHORT_TIMEOUT_MS)) {
            device.findObject(By.desc(SHOW_ROOTS_PATTERN))?.click()
            click(By.text(DOWNLOADS_PATTERN), SHORT_TIMEOUT_MS)
            check(click(By.text(name), PICKER_TIMEOUT_MS)) { "$name is not shown in the system picker" }
        }
    }

    /**
     * Clicks what [selector] finds within [timeoutMs], and whether it was there. The picker draws its lists again as
     * they load and as its side panel moves, which replaces what was found before the click reached it: it is then
     * found again.
     */
    private fun click(selector: BySelector, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            val left = deadline - SystemClock.uptimeMillis()
            val found = if (left > 0) device.wait(Until.findObject(selector), left) else null
            if (found == null) return false
            try {
                found.click()
                return true
            } catch (_: StaleObjectException) {
                // Drawn again between finding and clicking: look again.
            }
        }
    }

    private companion object {
        const val PICKER_TIMEOUT_MS = 15_000L
        const val SHORT_TIMEOUT_MS = 3_000L

        // AOSP ships com.android.documentsui; some builds use com.google.android.documentsui.
        val DOCUMENTS_UI_PACKAGE_PATTERN = Regex(".*documentsui").toPattern()
        val SHOW_ROOTS_PATTERN = Regex("Show roots").toPattern()
        val DOWNLOADS_PATTERN = Regex("Downloads?").toPattern()
    }
}
