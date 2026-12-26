// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A document another app lends for as long as it is shown, as messengers do (docs/adr/0063-lent-documents.md). */
@RunWith(AndroidJUnit4::class)
class LentDocumentEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val copy = "papricot-lent-${System.currentTimeMillis()}.pdf"
    private var file: DownloadsTestFile? = null

    @Before
    fun startFresh() = app.clear()

    @After
    fun cleanUp() {
        file?.delete()
        app.shell("rm -f /storage/emulated/0/Download/$copy")
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aRecentDocumentWhoseLoanEndedSaysSoRatherThanThatItIsGone() {
        openLent()
        app.device.pressBack()

        app.start()
        app.find(By.text(NAME)).click()
        app.find(By.text(app.string("home_access_ended", NAME)))
        assertThat(app.shows(By.text(app.string("home_missing", NAME)))).isFalse()
    }

    @Test
    fun aCopySavedFromTheNoticeOpensAgainFromTheRecentDocuments() {
        openLent()
        app.find(By.text(app.string("viewer_lent")))
        app.find(By.text(app.string("viewer_lent_action"))).click()
        SystemPicker(app.device).create(copy)
        app.find(By.text(copy))
        assertThat(app.shows(By.text(app.string("viewer_lent")))).isFalse()

        app.forceStop()
        app.start()
        app.find(By.text(copy)).click()
        awaitPageOne()
    }

    @Test
    fun aPickedDocumentIsNotSaidToBeLent() {
        val picked = DownloadsTestFile(instrumentation).also { file = it }
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(picked.name)
        awaitPageOne()
        // Longer than the notice takes to come.
        Thread.sleep(NOTICE_MS)
        assertThat(app.shows(By.text(app.string("viewer_lent")))).isFalse()
    }

    /** As tapping the document in the other app does. */
    private fun openLent() {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(LendingProvider.uri(NAME), "application/pdf")
            .setPackage("eu.gn33.papricot")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        instrumentation.context.startActivity(view)
        awaitPageOne()
    }

    private fun awaitPageOne() = app.find(By.desc(app.string("viewer_page_of", 1, SmokeDocument.PAGE_COUNT)))

    private companion object {
        const val NAME = "lent.pdf"
        const val NOTICE_MS = 3_000L
    }
}
