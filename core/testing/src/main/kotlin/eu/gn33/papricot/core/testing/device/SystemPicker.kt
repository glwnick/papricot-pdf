// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.device

import androidx.test.uiautomator.By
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
        var file = device.wait(Until.findObject(By.text(name)), SHORT_TIMEOUT_MS)
        if (file == null) {
            device.findObject(By.desc(SHOW_ROOTS_PATTERN))?.click()
            device.wait(Until.findObject(By.text(DOWNLOADS_PATTERN)), SHORT_TIMEOUT_MS)?.click()
            file = device.wait(Until.findObject(By.text(name)), PICKER_TIMEOUT_MS)
        }
        checkNotNull(file) { "$name is not shown in the system picker" }.click()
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
