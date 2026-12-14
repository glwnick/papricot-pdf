// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.engine.SearchDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.viewer.R as ViewerR

/** Searching a real file with the real engine and the keyboard on screen. */
@RunWith(AndroidJUnit4::class)
class SearchEndToEndTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private var keyboardSetting = ""

    /** Emulators have a hardware keyboard, with which Android hides the one on screen. */
    @Before
    fun askForTheKeyboardOnScreen() {
        keyboardSetting = device.executeShellCommand("settings get secure $KEYBOARD_SETTING").trim()
        device.executeShellCommand("settings put secure $KEYBOARD_SETTING 1")
    }

    @After
    fun resetTheKeyboard() {
        val reset = if (keyboardSetting == "null") "delete secure $KEYBOARD_SETTING" else "put secure $KEYBOARD_SETTING $keyboardSetting"
        device.executeShellCommand("settings $reset")
    }

    @Test
    fun theMatchesAreCountedAboveTheKeyboardAndTheListLeadsToOne() = withDocument {
        tap(By.desc(string(ViewerR.string.viewer_search)))
        waitFor(By.focused(true).clazz(EDIT_TEXT))
        assertWithMessage("keyboard shown").that(device.wait({ isKeyboardShown() }, TIMEOUT_MS)).isTrue()
        waitFor(By.clazz(EDIT_TEXT)).text = "cat"
        waitFor(count(1, 4))
        // A real tap, which the keyboard would take if it covered the button.
        tap(By.desc(string(ViewerR.string.viewer_search_next)))
        waitFor(count(2, 4))
        assertWithMessage("keyboard still shown").that(isKeyboardShown()).isTrue()

        tap(By.desc(string(ViewerR.string.viewer_search_results)))
        tap(By.text(SearchDocument.OTHER_PAGE))
        waitFor(count(4, 4))
    }

    @Test
    fun aWordHyphenatedOverTwoLinesIsFound() = withDocument {
        tap(By.desc(string(ViewerR.string.viewer_search)))
        waitFor(By.clazz(EDIT_TEXT)).text = "hyphenated"
        waitFor(count(1, 1))
    }

    private fun withDocument(block: () -> Unit) {
        val file = instrumentation.context.copyAssetToFile(SearchDocument.ASSET, context.cacheDir)
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/pdf")
        ActivityScenario.launch<MainActivity>(request.setClass(context, MainActivity::class.java)).use {
            waitFor(By.desc(context.getString(ViewerR.string.viewer_page_of, 1, 2)))
            block()
        }
    }

    private fun isKeyboardShown() = "mInputShown=true" in device.executeShellCommand("dumpsys input_method")

    private fun string(id: Int) = context.getString(id)

    /** What TalkBack says of the count starts with it. */
    private fun count(index: Int, count: Int): BySelector =
        By.descStartsWith(context.getString(ViewerR.string.viewer_search_spoken, "$index of $count", "", "").substringBefore(","))

    /**
     * Taps what [selector] finds. A panel that is still coming in draws its rows again, and a row found just before
     * that is gone (`StaleObjectException`, seen on Android 9 under load), so it is found again once.
     */
    private fun tap(selector: BySelector) = try {
        waitFor(selector).click()
    } catch (expected: StaleObjectException) {
        waitFor(selector).click()
    }

    private fun waitFor(selector: BySelector) = device.wait(Until.findObject(selector), TIMEOUT_MS).also {
        assertWithMessage("$selector shown").that(it).isNotNull()
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val EDIT_TEXT = "android.widget.EditText"
        const val KEYBOARD_SETTING = "show_ime_with_hard_keyboard"
    }
}
