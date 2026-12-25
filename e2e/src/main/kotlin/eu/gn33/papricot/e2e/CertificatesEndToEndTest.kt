// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.TestCertificates
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Certificates from the settings (docs/adr/0060-certificates.md): one imported from a file through the system's picker,
 * which is there after the app was stopped and whose key is in none of the app's files.
 */
@RunWith(AndroidJUnit4::class)
class CertificatesEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val android = AndroidCredentials(instrumentation, app)
    private val copies = SignedCopies(instrumentation, app)
    private var file: DownloadsTestFile? = null

    @Before
    fun startFresh() {
        app.clear()
    }

    @After
    fun cleanUp() {
        android.clear()
        copies.delete()
        file?.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aCertificateFileIsImportedAndItsKeyIsInNoFile() {
        val downloaded = DownloadsTestFile(instrumentation, TestCertificates.RSA).also { file = it }
        openCertificates()
        app.find(By.text(app.string("sign_certificate_import"))).click()
        SystemPicker(app.device).pick(downloaded.name)

        app.find(By.text(app.string("sign_certificate_password_title")))
        answer("wrong")
        app.find(By.text(app.string("sign_certificate_password_wrong")))
        answer(TestCertificates.PASSWORD)
        app.find(By.text("Ana Pop"))

        app.forceStop()
        assertThat(filesOfTheApp().filter { "certificate" in it }).isEmpty()
        openCertificates()
        app.find(By.text("Ana Pop")).click()
        app.scrolledTo(By.text(app.string("sign_certificate_delete"))).click()
        app.find(By.text(app.string("sign_delete"))).click()
        app.find(By.text(app.string("sign_certificate_deleted")))
        assertThat(app.shows(By.text("Ana Pop"))).isFalse()
    }

    /** One installed in Android signs from there: the app is given the use of its key, and never the key. */
    @Test
    fun aCertificateInstalledInAndroidIsChosenThereAndSigns() {
        copies.forget(FOR_HOST)
        android.install(TestCertificates.LEGACY, TestCertificates.PASSWORD)
        openCertificates()
        app.find(By.text(app.string("sign_certificate_android"))).click()
        android.choose()
        app.find(By.text("Ana Pop"))

        val form = DownloadsTestFile(instrumentation, FormsDocument.ASSET).also { file = it }
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(form.name)
        app.find(By.text(app.string("viewer_form_notice_action"))).click()
        app.find(By.descContains(app.string("viewer_fill_kind_signature"))).click()
        app.find(By.text(app.string("sign_digitally"))).click()
        app.find(By.text("Ana Pop"))
        copies.handToTheHost(copies.sign(), FOR_HOST, "{\"signers\": [\"Ana Pop\"]}")
    }

    private fun answer(password: String) {
        app.find(By.clazz("android.widget.EditText")).text = password
        app.find(By.text(app.string("sign_certificate_password_import")).enabled(true)).click()
    }

    private fun openCertificates() {
        app.start()
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        app.scrolledTo(By.text(app.string("settings_certificates"))).click()
        app.find(By.text(app.string("sign_certificates_title")))
    }

    private fun filesOfTheApp() =
        app.shell("run-as $PACKAGE find . -type f").lines().filter { it.isNotBlank() && "code_cache" !in it }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"

        /** What the signed form is called for the checks on the host. */
        const val FOR_HOST = "from-android"
    }
}
