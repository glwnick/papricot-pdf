// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A recent document survives the app being stopped (docs/adr/0017-recents.md): open a file through the system picker,
 * go back, stop the app as Android does when it needs the memory, start it again, tap the file on home, and see page
 * 1. The app keeps read access through the permission it took; without it, the file could not be read again.
 */
@RunWith(AndroidJUnit4::class)
class ReopenRecentTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aRecentDocumentOpensAgainAfterTheAppWasStopped() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(pageOneLabel()))
        app.device.pressBack()
        // Home lists the file once the viewer has recorded it.
        app.find(By.text(file.name))

        app.forceStop()

        app.start()
        app.find(By.text(file.name)).click()
        val page = app.find(By.desc(pageOneLabel()))
        check(app.shows(By.text(file.name))) { "The viewer does not show the file's name" }
        DownloadsTestFile.assertLooksLikeSmokePage(app.screenshot(), page.visibleBounds)
    }

    private fun pageOneLabel() = app.string("viewer_page_of", 1, SmokeDocument.PAGE_COUNT)
}
