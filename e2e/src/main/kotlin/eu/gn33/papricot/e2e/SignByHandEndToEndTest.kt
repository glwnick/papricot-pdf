// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.FormsDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Signing a form by hand (docs/adr/0058-placing-signatures.md): a signature made while signing and kept is placed in a
 * signature field, the kept one is placed again elsewhere with the date, and both are in the saved file.
 */
@RunWith(AndroidJUnit4::class)
class SignByHandEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private var file: DownloadsTestFile? = null

    @Before
    fun startFresh() {
        app.clear()
    }

    @After
    fun cleanUp() {
        file?.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aFormSignedByHandHoldsItsSignaturesOnceSaved() {
        val form = DownloadsTestFile(instrumentation, FormsDocument.ASSET).also { file = it }
        open(form)
        app.find(By.text(app.string("viewer_form_notice_action"))).click()

        app.find(By.desc(app.string("viewer_fill_described", "Signature", app.string("viewer_fill_kind_signature")))).click()
        app.find(By.text(app.string("sign_new_title"))).click()
        // Whoever cannot draw hears at the pad what else there is.
        app.find(By.desc(app.string("sign_pad")))
        app.find(By.text(app.string("sign_type"))).click()
        app.find(By.clazz("android.widget.EditText")).text = "Ana Pop"
        app.find(By.text(app.string("sign_use")).enabled(true)).click()
        // Back on the page, in the field, selected.
        app.find(By.desc(app.string("viewer_selection_delete")))
        app.find(By.desc(app.string("viewer_sign_signature")))

        // The one kept while signing is there to choose, and goes with the date this time.
        app.find(By.desc(app.string("viewer_sign"))).click()
        app.find(By.text(app.string("sign_with_date"))).click()
        app.find(By.checkable(true).checked(true))
        app.find(By.clickable(true).hasDescendant(By.desc(app.string("sign_kind_signature")))).click()
        app.find(By.desc(app.string("viewer_selection_delete")))
        app.find(By.descStartsWith(app.string("viewer_sign_signature") + ", "))

        save()
        val saved = String(form.bytes(), Charsets.ISO_8859_1)
        assertThat(Regex("/Name ?/Signature").findAll(saved).count()).isEqualTo(2)

        // Opened again, both are still there, to move or delete.
        app.forceStop()
        open(form)
        app.find(By.desc(app.string("viewer_fill"))).click()
        app.find(By.descStartsWith(app.string("viewer_sign_signature") + ", ")).click()
        app.find(By.desc(app.string("viewer_selection_delete")))
    }

    private fun open(form: DownloadsTestFile) {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(form.name)
        app.find(By.desc(app.string("viewer_page_of", 1, 2)))
    }

    /** Leaves the mode and saves, until the menu's Save has nothing left to save. */
    private fun save() {
        app.find(By.desc(app.string("viewer_fill_done"))).click()
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save"))).click()
        val isSaved = app.device.wait({
            app.find(By.desc(app.string("viewer_more_options"))).click()
            // The label is a child of the menu item, which is the one disabled.
            val done = !app.find(By.text(app.string("viewer_save"))).parent.isEnabled
            app.device.pressBack()
            app.device.wait(Until.gone(By.text(app.string("viewer_save"))), TIMEOUT_MS)
            done
        }, TIMEOUT_MS)
        assertThat(isSaved).isTrue()
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
