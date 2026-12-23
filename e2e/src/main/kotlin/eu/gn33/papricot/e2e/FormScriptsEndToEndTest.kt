// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.ScriptsDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A form whose scripts check and calculate, filled in as a reader does it, with the scripts on and turned off in Settings. */
@RunWith(AndroidJUnit4::class)
class FormScriptsEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private var file: DownloadsTestFile? = null

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation, ScriptsDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file?.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aFormChecksAndCalculatesAsItIsFilledIn() {
        app.start()
        open()
        fill("quantity", "3")
        fill("price", "12.5")
        awaitState("price", "12.5")
        fill("quantity", "many")
        app.find(By.text(app.string("viewer_script_refused_title")))
        app.find(By.text(app.string("viewer_script_edit"))).click()
        awaitText("many")
        app.find(By.focused(true).clazz(EDIT_TEXT)).text = "4"
        close()
        awaitState("quantity", "4")

        fill("asks", "Noa")
        app.find(By.text("Replace the name?"))
        app.find(By.text(app.string("viewer_script_yes"))).click()
        awaitState("asks", "Noa")

        fill("speaks", "Dana")
        app.find(By.text("Thank you, Dana."))
        app.find(By.text(app.string("ui_ok"))).click()
        awaitState("speaks", "Dana")
    }

    @Test
    fun turnedOffInSettingsTheFormTakesAnythingAndSaysNothing() {
        app.start()
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        val label = app.string("settings_form_scripts")
        app.scrolledTo(By.text(label)).click()
        app.find(By.text(app.string("settings_form_scripts_off")))
        app.device.pressBack()

        open()
        fill("quantity", "many")
        awaitState("quantity", "many")
        fill("speaks", "Dana")
        awaitState("speaks", "Dana")
        check(!app.device.hasObject(By.text("Thank you, Dana."))) { "The form's script spoke while scripts are off" }
    }

    private fun open() {
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(checkNotNull(file).name)
        app.find(By.desc(app.string("viewer_page_of", 1, 2)))
        app.find(By.text(app.string("viewer_form_notice_action"))).click()
        app.find(By.desc(app.string("viewer_fill_done")))
    }

    private fun fill(name: String, value: String) {
        field(name).click()
        app.find(By.focused(true).clazz(EDIT_TEXT)).text = value
        awaitText(value)
        close()
    }

    /** Closes the open field with Back, which first puts away a keyboard that is up. */
    private fun close() {
        // One more than it takes would leave the mode, so each gets the time it needs.
        repeat(2) {
            app.device.pressBack()
            if (app.device.wait(Until.gone(By.focused(true).clazz(EDIT_TEXT)), CLOSE_MS) == true) return
        }
        error("The field did not close")
    }

    private fun field(name: String): UiObject2 =
        app.find(By.desc(app.string("viewer_fill_described", name, app.string("viewer_fill_kind_text"))))

    private fun awaitText(value: String) {
        val held = app.device.wait({ app.device.findObject(By.focused(true).clazz(EDIT_TEXT))?.text == value }, TIMEOUT_MS)
        check(held == true) { "The open field does not hold $value" }
    }

    /** Waits until the field [name] holds [value], as opening it shows. */
    private fun awaitState(name: String, value: String) {
        app.device.wait(Until.gone(By.focused(true).clazz(EDIT_TEXT)), TIMEOUT_MS)
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (true) {
            field(name).click()
            val held = app.device.wait(Until.findObject(By.focused(true).clazz(EDIT_TEXT)), TIMEOUT_MS)?.text
            close()
            if (held == value) return
            check(System.currentTimeMillis() < deadline) { "$name holds $held, not $value" }
        }
    }

    private companion object {
        const val EDIT_TEXT = "android.widget.EditText"
        const val TIMEOUT_MS = 20_000L
        const val CLOSE_MS = 3_000L
    }
}
