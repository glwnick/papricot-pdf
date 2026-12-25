// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.TestCertificates
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Filling in a real form and signing it with a certificate, as a person does (docs/adr/0061-signing-flow.md).
 * `tools/interop/check-signed.py` then has pdfsig and pyHanko validate the signed copy.
 */
@RunWith(AndroidJUnit4::class)
class SignFormEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val files = mutableListOf<DownloadsTestFile>()
    private val copies = SignedCopies(instrumentation, app)

    @Before
    fun startFresh() {
        app.clear()
        copies.forget(FOR_HOST)
    }

    @After
    fun cleanUp() {
        files.forEach(DownloadsTestFile::delete)
        copies.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aFormIsFilledInAndSignedIntoACopyAndTheOriginalStaysAsItWas() {
        val original = File(CORPUS, FORM)
        check(original.canRead()) { "The test corpus is not on the device: run tools/corpus/push.sh" }
        val certificate = download(DownloadsTestFile(instrumentation, TestCertificates.RSA))
        val form = download(DownloadsTestFile(instrumentation, original))
        import(certificate)

        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(form.name)
        app.find(By.desc(app.string("viewer_page_of", 1, PAGES)))
        app.find(By.text(app.string("viewer_form_notice_action"))).click()
        app.find(By.desc(app.string("viewer_fields_next"))).click()
        app.find(By.focused(true).clazz("android.widget.EditText")).text = VALUE

        scrolledToField().click()
        app.find(By.text(app.string("sign_digitally"))).click()
        app.find(By.text("Ana Pop"))
        app.scrolledTo(By.text(app.string("sign_document_reason"))).click()
        app.find(By.focused(true).clazz("android.widget.EditText")).text = REASON
        app.scrolledTo(By.text(app.string("sign_document_unsaved")))
        val copy = copies.sign()
        // The signed copy shows in its place, and the user's own signature is one to trust.
        app.find(By.text(app.string("viewer_signed_valid")))

        assertThat(form.bytes()).isEqualTo(original.readBytes())
        copies.handToTheHost(
            copy,
            FOR_HOST,
            "{\"signers\": [\"Ana Pop\"], \"original\": \"$ORIGINAL\", \"corpus\": \"$ORIGINAL\", " +
                "\"reason\": \"$REASON\", \"values\": {\"$FIELD\": \"$VALUE\"}}",
        )
    }

    private fun download(file: DownloadsTestFile): DownloadsTestFile = file.also { files += it }

    private fun import(certificate: DownloadsTestFile) {
        app.start()
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        app.scrolledTo(By.text(app.string("settings_certificates"))).click()
        app.find(By.text(app.string("sign_certificate_import"))).click()
        SystemPicker(app.device).pick(certificate.name)
        app.find(By.text(app.string("sign_certificate_password_title")))
        app.find(By.clazz("android.widget.EditText")).text = TestCertificates.PASSWORD
        app.find(By.text(app.string("sign_certificate_password_import")).enabled(true)).click()
        app.find(By.text("Ana Pop"))
    }

    /** The form's signature field, on its second page, scrolled to by hand to where the bars leave it free. */
    private fun scrolledToField(): UiObject2 {
        val field = By.pkg(PACKAGE).descContains(app.string("viewer_fill_kind_signature"))
        val middle = app.device.displayWidth / 2
        val height = app.device.displayHeight
        val low = (height * LOW).toInt()
        val high = (height * HIGH).toInt()
        repeat(MAX_SWIPES) {
            app.device.findObject(field)?.let { if (it.visibleCenter.y in high..low) return it }
            app.device.swipe(middle, low, middle, high, SWIPE_STEPS)
            app.device.waitForIdle()
        }
        error("The signature field is not shown")
    }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"
        const val CORPUS = "/data/local/tmp/papricot-corpus/forms"
        const val FORM = "va-21-0966.pdf"
        const val PAGES = 2

        /** The form's path in the corpus, on the host. */
        const val ORIGINAL = "forms/$FORM"

        /** Its first field, and what is typed there. */
        const val FIELD = "F[0].Page_1[0].ClaimantsSocialSecurityNumber_FirstThreeNumbers[0]"
        const val VALUE = "123"
        const val REASON = "I approve"

        /** What the signed form is called for the checks on the host. */
        const val FOR_HOST = "form"

        /** The part of the screen's height the bars leave free. */
        const val HIGH = 0.3f
        const val LOW = 0.6f
        const val MAX_SWIPES = 40
        const val SWIPE_STEPS = 40
    }
}
