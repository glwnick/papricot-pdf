// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A real form, the W-9 of the test corpus (tools/corpus/forms.py), filled in as a reader does it in Fill & Sign mode
 * (docs/adr/0050-fill-mode.md): from the notice the form brings when it opens, a tap on each field, typing, Save. The
 * file opens again with the values, and goes to the host, where tools/corpus/check-filled.py checks with
 * `roundtrip.py --filled` that Poppler, Ghostscript, PDFium and pdf.js find the values and draw them.
 */
@RunWith(AndroidJUnit4::class)
class FillFormEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        val form = File(CORPUS, FORM)
        check(form.canRead()) { "The test corpus is not on the device: run tools/corpus/push.sh" }
        file = DownloadsTestFile(instrumentation, form)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aFormFilledInAndSavedOpensAgainWithItsValues() {
        open()
        app.find(By.text(app.string("viewer_form_notice_action"))).click()
        app.find(By.desc(app.string("viewer_fill_done")))
        for ((name, value) in VALUES) {
            field(name).click()
            val editor = editor()
            editor.text = value
            check(app.device.wait({ editor().text == value }, TIMEOUT_MS) == true) { "$name holds ${editor().text}, not $value" }
        }
        app.find(By.desc(app.string("viewer_fill_done"))).click()
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save"))).click()
        awaitSaved()
        handToTheHost()

        // Opened again, from the file, each field holds what was typed.
        app.device.pressBack()
        app.find(By.text(app.string("home_open_pdf")))
        app.forceStop()
        open()
        app.find(By.text(app.string("viewer_form_notice_action"))).click()
        app.find(By.desc(app.string("viewer_fill_done")))
        for ((name, value) in VALUES) {
            field(name).click()
            check(app.device.wait({ editor().text == value }, TIMEOUT_MS) == true) { "$name holds ${editor().text}, not $value" }
        }
    }

    private fun open() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_page_of", 1, PAGES)))
    }

    /** The field named [name] over the page, as TalkBack names a text field without a label of its own. */
    private fun field(name: String): UiObject2 {
        val kind = app.string("viewer_fill_kind_text")
        return app.find(By.desc(app.string("viewer_fill_described", name, kind)))
    }

    /** The text field a form field is filled in with: the one with the keyboard's focus. */
    private fun editor(): UiObject2 = app.find(By.focused(true).clazz("android.widget.EditText"))

    /** Waits until the save is done: the menu's Save has nothing left to save. */
    private fun awaitSaved() {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (true) {
            app.find(By.desc(app.string("viewer_more_options"))).click()
            // The label is a child of the menu item, which is the one disabled.
            val saved = !app.find(By.text(app.string("viewer_save"))).parent.isEnabled
            app.device.pressBack()
            app.device.wait(Until.gone(By.text(app.string("viewer_save"))), TIMEOUT_MS)
            if (saved) return
            check(System.currentTimeMillis() < deadline) { "The form was not saved" }
            Thread.sleep(POLL_MS)
        }
    }

    /** The saved file and the values it must hold, where `adb` finds them once the test app is gone. */
    private fun handToTheHost() {
        val folder = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "filled")
        folder.deleteRecursively()
        check(folder.mkdirs()) { "No folder for the filled form" }
        File(folder, FORM).writeBytes(file.bytes())
        File(folder, FORM.removeSuffix(".pdf") + ".json").writeText(JSONObject(VALUES).toString())
        shell("rm -rf $FOR_HOST")
        shell("mkdir -p $FOR_HOST/forms")
        shell("cp ${File(folder, FORM).absolutePath} ${File(folder, FORM.removeSuffix(".pdf") + ".json").absolutePath} $FOR_HOST/forms")
        folder.deleteRecursively()
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            // Reading the output to its end waits for the command to finish.
            val _ = it.readBytes()
        }
    }

    private companion object {
        const val CORPUS = "/data/local/tmp/papricot-corpus/forms"
        const val FORM = "irs-w9-2024.pdf"
        const val PAGES = 6

        /** Where tools/corpus/check-filled.py finds the filled forms, by their path in the corpus. */
        const val FOR_HOST = "/data/local/tmp/papricot-filled"
        const val TIMEOUT_MS = 20_000L
        const val POLL_MS = 300L

        /** The name, the address and the first part of the social security number (a comb of three). */
        val VALUES = linkedMapOf(
            "topmostSubform[0].Page1[0].f1_01[0]" to "Dana Levi",
            "topmostSubform[0].Page1[0].Address_ReadOrder[0].f1_07[0]" to "12 Main Street",
            "topmostSubform[0].Page1[0].f1_11[0]" to "123",
        )
    }
}
