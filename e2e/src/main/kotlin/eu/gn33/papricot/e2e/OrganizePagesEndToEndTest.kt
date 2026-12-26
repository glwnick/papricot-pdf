// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Point
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PagesDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pages organized through the app (docs/adr/0066-organizing-pages.md): one is dragged, one deleted and one turned, Android
 * stops the app before any of it is saved, and what comes back is saved into the file. The file is left where
 * `tools/corpus/check-organized.py` has other readers say which page is where: two, three, one, five, six, and seven turned.
 */
@RunWith(AndroidJUnit4::class)
class OrganizePagesEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        // What a run before left must not pass for this one's.
        app.shell("rm -rf $FOR_HOST")
        file = DownloadsTestFile(instrumentation, PagesDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    /** The page labelled [label], which moves with it, in place [number] of [count]. */
    private fun page(label: String, number: Int, count: Int): UiObject2 =
        app.find(By.desc(app.string("viewer_page_label_of", label, number, count)))

    private fun tap(label: String) = app.find(By.desc(app.string(label)).enabled(true)).click()

    @Test
    fun pagesOrganizedComeBackAfterTheAppWasStoppedAndAreSavedInTheirNewOrder() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_organize"))).click()
        app.find(By.desc(app.string("viewer_organize_done")))
        app.device.waitForIdle()

        // The first page goes after the third.
        val third = page("1", THIRD, PAGES).visibleBounds
        page("i", 1, PAGES).drag(Point(third.right - third.width() / EDGE, third.centerY()), DRAG_SPEED)
        app.find(By.desc(app.string("viewer_undo")).enabled(true))
        app.device.waitForIdle()

        // Labels are numbered on in the order pages have now.
        page("2", THIRD, PAGES)
        page("3", FOURTH, PAGES).click()
        tap("viewer_pages_delete")
        page("A-2", LEFT, LEFT).click()
        tap("viewer_pages_rotate")
        app.device.waitForIdle()

        app.leaveAndKill()
        app.resume()
        app.find(By.text(app.string("viewer_restore_title")))
        app.find(By.text(app.string("viewer_restore"))).click()
        page("A-2", LEFT, LEFT)

        // Organizing is on again, as it was left.
        tap("viewer_organize_done")
        tap("viewer_more_options")
        app.find(By.text(app.string("viewer_save")).enabled(true)).click()
        app.find(By.text(app.string("viewer_saved")))

        app.shell("mkdir -p $FOR_HOST")
        app.shell("cp $DOWNLOADS/${file.name} $FOR_HOST/organized.pdf")
        assertWithMessage("The file is on its way to the host").that(app.shell("ls $FOR_HOST").lines()).contains("organized.pdf")

        // Opened again, it has the pages left.
        app.forceStop()
        app.start()
        app.find(By.text(file.name)).click()
        app.find(By.text(app.string("viewer_page_label_of", "i", 1, LEFT)))
    }

    private companion object {
        const val FOR_HOST = "/data/local/tmp/papricot-organized"
        const val DOWNLOADS = "/storage/emulated/0/Download"
        const val THIRD = 3
        const val FOURTH = 4

        /** How many pages are left once one is deleted. */
        const val LEFT = 6
        const val DRAG_SPEED = 1_500

        /** How much of a page's width from its edge a page is let go: well on its far side. */
        const val EDGE = 8
        val PAGES = PagesDocument.WORDS.size
    }
}
