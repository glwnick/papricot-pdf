// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.os.Build
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Saved signatures from the settings (docs/adr/0057-signature-vault.md): one typed is there after the app was stopped, no
 * file of the app holds its picture, and with the lock on, it shows only after the screen lock's PIN.
 */
@RunWith(AndroidJUnit4::class)
class SignatureVaultEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)

    @Before
    fun startFresh() {
        removeScreenLock()
        app.clear()
    }

    @After
    fun cleanUp() {
        removeScreenLock()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aSavedSignatureIsKeptEncryptedAndCanBeDeleted() {
        openSignatures()
        app.find(By.text(app.string("sign_empty_title")))
        saveTypedSignature()

        app.forceStop()
        openSignatures()
        app.find(signature())
        assertNoFileHoldsAPicture()

        app.find(By.desc(app.string("sign_delete"))).click()
        app.find(By.text(app.string("sign_empty_title")))
        app.find(By.text(app.string("ui_undo"))).click()
        app.find(signature())
    }

    @Test
    fun aLockedVaultOpensOnlyWithTheScreenLock() {
        app.shell("locksettings set-pin $PIN")
        openSignatures()
        saveTypedSignature()
        app.find(By.text(app.string("sign_lock"))).click()
        enterPin()
        app.find(By.checkable(true).checked(true))

        app.forceStop()
        openSignatures()
        app.find(By.text(app.string("sign_locked_title")))
        assertThat(app.shows(signature())).isFalse()
        app.find(By.text(app.string("sign_unlock"))).click()
        // Android 9 asks on a screen of its own, below which turning the phone makes the app's screen anew.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) turnOnceAsked()
        enterPin()
        app.find(signature())
        assertNoFileHoldsAPicture()
        app.device.setOrientationNatural()

        // Without the screen lock Android destroys the key: the signature is lost, and the app says so.
        app.forceStop()
        removeScreenLock()
        openSignatures()
        app.find(By.textStartsWith("1 signature can"))
        assertThat(app.shows(signature())).isFalse()
    }

    /** The title of Android's own screen that asks for the PIN. */
    private val prompt
        get() = By.pkg(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "com.android.systemui" else "com.android.settings").text(TITLE)

    private fun signature() = By.desc(app.string("sign_kind_signature"))

    private fun openSignatures() {
        app.start()
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        app.scrolledTo(By.text(app.string("settings_signatures"))).click()
    }

    private fun saveTypedSignature() {
        app.find(By.text(app.string("sign_add"))).click()
        app.find(By.text(app.string("sign_type"))).click()
        app.find(By.clazz("android.widget.EditText")).text = "Ana Pop"
        app.find(By.text(app.string("sign_save")).enabled(true)).click()
        app.find(signature())
    }

    /** Turns the phone once Android asks for the PIN: turned while its screen is only starting, Android 9 starts it twice. */
    private fun turnOnceAsked() {
        awaitPrompt()
        app.device.setOrientationLeft()
        // Android's screen is made anew as well, and what is typed before that is lost.
        app.device.waitForIdle()
    }

    private fun awaitPrompt() {
        checkNotNull(app.device.wait(Until.findObject(prompt), PROMPT_TIMEOUT_MS)) { "Android did not ask for the PIN" }
    }

    /** Types the PIN into Android's own screen, once it has replaced the app's. */
    private fun enterPin() {
        awaitPrompt()
        app.shell("input text $PIN")
        app.device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        check(app.device.wait(Until.gone(prompt), PROMPT_TIMEOUT_MS)) { "The PIN was not taken" }
    }

    private fun removeScreenLock() {
        app.shell("locksettings clear --old $PIN")
    }

    /** Looks for the start of a PNG anywhere in each file the app keeps for the signatures, and for what was typed. */
    private fun assertNoFileHoldsAPicture() {
        val files = app.shell("run-as $PACKAGE find . -type f").lines().filter { it.isNotBlank() && "code_cache" !in it }
        assertThat(files.filter { it.endsWith(".signature") }).hasSize(1)
        for (text in listOf("IHDR", "IDAT", "Ana Pop")) {
            val holding = app.shell("run-as $PACKAGE grep -rlaF ${text.substringBefore(' ')} files no_backup databases").lines()
            assertWithMessage("Files with $text").that(holding.filter { it.isNotBlank() && "signature" in it }).isEmpty()
        }
    }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"
        const val PIN = "1357"
        val TITLE = Regex("Confirm it.s you").toPattern()
        const val PROMPT_TIMEOUT_MS = 15_000L
    }
}
