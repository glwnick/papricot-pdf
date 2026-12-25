// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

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

/** A copy saved is the document shown from then on (docs/adr/0036-saving.md), whatever Android does with the screen. */
@RunWith(AndroidJUnit4::class)
class SavedCopyEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private var file: DownloadsTestFile? = null
    private val copy = "papricot-copy-${System.currentTimeMillis()}.pdf"

    @Before
    fun startFresh() {
        app.clear()
    }

    @After
    fun cleanUp() {
        app.device.setOrientationNatural()
        app.device.unfreezeRotation()
        file?.delete()
        app.shell("rm -f /storage/emulated/0/Download/$copy")
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aSavedCopyStaysTheDocumentShownWhenTheScreenTurnsAndWhenAndroidStoppedTheApp() {
        val original = DownloadsTestFile(instrumentation).also { file = it }
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(original.name)
        app.find(By.desc(app.string("viewer_page_of", 1, SmokeDocument.PAGE_COUNT)))

        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save_copy"))).click()
        SystemPicker(app.device).create(copy)
        app.find(By.text(copy))

        app.device.setOrientationLeft()
        awaitCopy(original)

        app.leaveAndKill()
        app.resume()
        awaitCopy(original)
    }

    /** The copy is shown, and still is once whatever opens had time to. */
    private fun awaitCopy(original: DownloadsTestFile) {
        app.device.waitForIdle()
        Thread.sleep(SETTLE_MS)
        app.find(By.desc(app.string("viewer_page_of", 1, SmokeDocument.PAGE_COUNT)))
        assertThat(app.shows(By.text(original.name))).isFalse()
        assertThat(app.shows(By.text(copy))).isTrue()
    }

    private companion object {
        /** Longer than opening the document takes. */
        const val SETTLE_MS = 2_000L
    }
}
