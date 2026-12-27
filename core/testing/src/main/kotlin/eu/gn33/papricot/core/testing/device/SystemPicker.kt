// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.device

import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

/**
 * The system file picker (DocumentsUI) as a user sees it, once an app has opened it: [pick] finds a file in Recent or
 * else in the Downloads root, and chooses it; [create] makes a file in Downloads, and [chooseFolder] gives the app a folder of it.
 */
class SystemPicker(private val device: UiDevice) {
    fun pick(name: String) {
        awaitOpen()
        if (!clickFile(name, SHORT_TIMEOUT_MS)) {
            openDownloads()
            check(clickFile(name, PICKER_TIMEOUT_MS, scrolls = true)) { "$name is not shown in the system picker" }
        }
    }

    /** Clicks the file [name], which has its name below it, or as Android 17 shows pictures only in its description. */
    private fun clickFile(name: String, timeoutMs: Long, scrolls: Boolean = false): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            if (click(By.text(name), LOOK_MS) || click(By.descStartsWith("$name,"), LOOK_MS)) return true
            // Folders come first, and what else is there may leave the file below what is shown.
            if (scrolls) swipeUp()
        } while (SystemClock.uptimeMillis() < deadline)
        return false
    }

    /** Creates the file [name] in Downloads, as asked for by an app that has something to save. */
    fun create(name: String) {
        awaitOpen()
        openDownloads()
        val field = By.pkg(DOCUMENTS_UI_PACKAGE_PATTERN).clazz("android.widget.EditText")
        checkNotNull(device.wait(Until.findObject(field), PICKER_TIMEOUT_MS)) { "The system picker asks for no name" }.text = name
        // Android 9's ignores Save while its list of roots still slides away, and notes the new file in a database before it
        // closes, which takes long while the disk still writes what a test made before.
        val saved = (1..SAVE_TRIES).any {
            val _ = click(By.res("android", "button1").enabled(true), SHORT_TIMEOUT_MS)
            device.wait(Until.gone(By.pkg(DOCUMENTS_UI_PACKAGE_PATTERN)), PICKER_TIMEOUT_MS)
        }
        check(saved) { "The system picker did not save $name" }
    }

    /** Lets the app use the folder [name] of Downloads. */
    fun chooseFolder(name: String) {
        awaitOpen()
        // Asked again, it opens in the folder it gave last.
        if (!isIn(name, LOOK_MS)) check(openFolder(name)) { "$name is not shown in the system picker" }
        // The folder is chosen, and then allowed.
        val chosen = (1..SAVE_TRIES).any {
            val _ = click(By.res("android", "button1").enabled(true), SHORT_TIMEOUT_MS)
            device.wait(Until.gone(By.pkg(DOCUMENTS_UI_PACKAGE_PATTERN)), SHORT_TIMEOUT_MS)
        }
        check(chosen) { "The system picker did not give $name" }
    }

    private fun swipeUp() {
        val middle = device.displayWidth / 2
        val _ = device.swipe(middle, device.displayHeight * 2 / 3, middle, device.displayHeight / 3, STEPS)
    }

    /** Whether the picker shows what is in the folder [name] within [timeoutMs]. */
    private fun isIn(name: String, timeoutMs: Long): Boolean {
        val named = device.wait(Until.hasObject(By.text(Pattern.compile("(Files in )?" + Pattern.quote(name)))), timeoutMs)
        return named && device.wait(Until.gone(listed(name)), timeoutMs)
    }

    /** The folder [name] in the list of files; Android 9 shows the name of the one that is open the same way, above them. */
    private fun listed(name: String): BySelector =
        By.res("android", "title").text(name).hasAncestor(By.res(DIRECTORY_LIST_PATTERN))

    /** Opens the folder [name] where the picker is, or in Downloads, scrolling to it. */
    private fun openFolder(name: String): Boolean {
        repeat(FOLDER_TRIES) {
            // Android 9's ignores a click while its list of roots still slides away: it is open once its files are listed.
            if (click(listed(name), SHORT_TIMEOUT_MS) && isIn(name, SHORT_TIMEOUT_MS)) return true
            // Android 9 has Downloads among its roots; later ones, which list no roots here, as a folder of the storage.
            if (device.hasObject(By.desc(SHOW_ROOTS_PATTERN))) {
                openDownloads()
            } else if (!click(By.res("android", "title").text("Download"), LOOK_MS)) {
                swipeUp()
            }
        }
        return false
    }

    private fun awaitOpen() {
        checkNotNull(device.wait(Until.findObject(By.pkg(DOCUMENTS_UI_PACKAGE_PATTERN).depth(0)), PICKER_TIMEOUT_MS)) {
            "The system picker did not open"
        }
    }

    private fun openDownloads() {
        if (!device.hasObject(By.desc(SHOW_ROOTS_PATTERN))) {
            val _ = click(By.text(DOWNLOADS_PATTERN), SHORT_TIMEOUT_MS)
            return
        }
        // Android 9's ignores a click while it still loads a folder, or while its list of roots slides in.
        val list = By.res(ROOTS_LIST_PATTERN)
        val opened = (1..SAVE_TRIES).any {
            if (!device.hasObject(list)) {
                val _ = click(By.desc(SHOW_ROOTS_PATTERN), LOOK_MS)
            }
            click(By.text(DOWNLOADS_PATTERN).hasAncestor(list), SHORT_TIMEOUT_MS) && device.wait(Until.gone(list), SHORT_TIMEOUT_MS)
        }
        check(opened) { "The system picker does not open Downloads" }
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
        const val LOOK_MS = 500L
        const val SAVE_TRIES = 4
        const val FOLDER_TRIES = 6
        const val STEPS = 20

        // AOSP ships com.android.documentsui; some builds use com.google.android.documentsui.
        val DOCUMENTS_UI_PACKAGE_PATTERN = Regex(".*documentsui").toPattern()
        val DIRECTORY_LIST_PATTERN = Regex(".*:id/dir_list").toPattern()
        val ROOTS_LIST_PATTERN = Regex(".*:id/roots_list").toPattern()
        val SHOW_ROOTS_PATTERN = Regex("Show roots").toPattern()
        val DOWNLOADS_PATTERN = Regex("Downloads?").toPattern()
    }
}
