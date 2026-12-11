// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Rect
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document opens again at the page and in the layout the reader left it in, however the app was stopped
 * (docs/adr/0018-remembered-place.md). The reader chooses "Page by page" and goes to page 6 of 7 first, which the
 * default layout would show somewhere else.
 */
@RunWith(AndroidJUnit4::class)
class RememberedPlaceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation, PageLabelsDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun itOpensAtTheSamePageAfterTheAppWasStoppedWhileReading() {
        val page = openAndGoToPageSix()
        // The reader reads on for a moment; then the app goes without any warning, as when the battery runs out.
        Thread.sleep(READING_MS)
        app.forceStop()

        app.start()
        app.find(By.text(file.name)).click()
        assertOnPageSix(page)
    }

    @Test
    fun itIsStillAtTheSamePageAfterAndroidStoppedTheAppInTheBackground() {
        val page = openAndGoToPageSix()
        app.leaveAndKill()

        app.resume()
        assertOnPageSix(page)
    }

    /** Returns where page 6 is on screen. */
    private fun openAndGoToPageSix(): Rect {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(pageLabel(1)))

        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_page_layout_menu"))).click()
        app.find(By.text(app.string("viewer_layout_paged"))).click()
        app.device.waitForIdle()
        app.device.pressBack()

        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_go_to_page_menu"))).click()
        app.find(By.clazz("android.widget.EditText")).text = PAGE.toString()
        app.find(By.text(app.string("viewer_go")).enabled(true)).click()
        app.find(By.desc(pageLabel(PAGE)))
        app.device.waitForIdle()
        return app.find(By.desc(pageLabel(PAGE))).visibleBounds
    }

    private fun assertOnPageSix(expected: Rect) {
        app.find(By.desc(pageLabel(PAGE)))
        app.device.waitForIdle()
        val bounds = app.find(By.desc(pageLabel(PAGE))).visibleBounds
        check(bounds == expected) { "Page $PAGE is at $bounds, not at $expected" }
        // Page by page shows no other page.
        check(!app.shows(By.desc(pageLabel(PAGE - 1))) && !app.shows(By.desc(pageLabel(PAGE + 1)))) { "The layout is not page by page" }
    }

    private fun pageLabel(page: Int) = app.string("viewer_page_of", page, PageLabelsDocument.LABELS.size)

    private companion object {
        const val PAGE = 6

        /** Longer than the viewer waits before it keeps a place. */
        const val READING_MS = 3_000L
    }
}
