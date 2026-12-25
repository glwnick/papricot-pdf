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
import eu.gn33.papricot.core.testing.engine.ValidationFixtures
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Opening documents others signed, as a person does (docs/adr/0062-signature-validation.md). */
@RunWith(AndroidJUnit4::class)
class ValidateSignaturesEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val files = mutableListOf<DownloadsTestFile>()

    @Before
    fun startFresh() = app.clear()

    @After
    fun cleanUp() {
        files.forEach(DownloadsTestFile::delete)
        app.clear()
        app.device.pressHome()
    }

    private fun open(fixture: String) {
        val file = DownloadsTestFile(instrumentation, ValidationFixtures.assetOf(fixture)).also { files += it }
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
    }

    @Test
    fun aSignerTheUserTrustsIsTrustedInTheNextDocumentToo() {
        open("valid")
        app.find(By.text(app.string("viewer_signed_not_trusted")))
        app.find(By.text(app.string("viewer_signed_action"))).click()
        app.find(By.text(app.string("viewer_signature_document_intact")))
        flickTheSheetOpen()
        app.scrolledTo(By.text(app.string("viewer_certificate_trust"))).click()
        app.find(By.text(app.string("viewer_certificate_trust_confirm"))).click()
        // On a small screen what the panel says of the signer is above what it shows now.
        val trust = By.text(app.string("viewer_certificate_trust"))
        assertThat(app.device.wait(Until.gone(trust), TIMEOUT_MS)).isTrue()

        app.forceStop()
        open("filled")
        app.find(By.text(app.string("viewer_signed_valid")))
        app.find(By.text(app.string("viewer_signed_action"))).click()
        app.find(By.text(app.string("viewer_signature_later_forms")))
    }

    /** The panel opens halfway, and the slow drag that scrolls a list would only pull it up a little and let it fall back. */
    private fun flickTheSheetOpen() {
        val device = app.device
        val middle = device.displayWidth / 2
        val title = app.find(By.text(app.string("viewer_signatures"))).visibleCenter.y
        device.swipe(middle, title, middle, device.displayHeight / TOP, FLICK_STEPS)
        device.waitForIdle()
    }

    @Test
    fun aDocumentChangedAfterSigningSaysSo() {
        open("page-changed")
        app.find(By.text(app.string("viewer_signed_changed")))
        app.forceStop()
        open("tampered")
        app.find(By.text(app.string("viewer_signed_invalid")))
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L

        /** The flick ends at this part of the screen's height, in this many steps of 5 ms. */
        const val TOP = 10
        const val FLICK_STEPS = 12
    }
}
