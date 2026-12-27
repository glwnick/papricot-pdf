// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PageLabelsDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Text typed on a page (docs/adr/0079-text-on-pages.md): it is there until the file is saved, part of the page from then on, and
 * a search finds it once the app is started again.
 */
@RunWith(AndroidJUnit4::class)
class TextOnPageEndToEndTest {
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

    private fun page(): UiObject2 = app.find(By.desc(app.string("viewer_page_of", 1, PageLabelsDocument.LABELS.size)))

    @Test
    fun typedTextIsSavedIntoThePageAndFoundThere() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        val _ = page()

        app.find(By.desc(app.string("viewer_edit"))).click()
        app.find(By.text(app.string("viewer_text_box_hint_box")))
        app.device.waitForIdle()
        val place = page().visibleBounds
        app.device.click(place.left + place.width() / PLACE, place.top + place.height() / PLACE)
        app.find(By.clazz(EditText::class.java)).text = TEXT
        // Done finishes the text, and leaves Edit mode.
        app.findStill(app.string("viewer_annotate_done")).click()
        app.find(By.desc(app.string("viewer_edit")))
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save")).enabled(true)).click()
        app.find(By.text(app.string("viewer_saved_text_settled")))

        app.forceStop()
        app.start()
        app.find(By.text(file.name)).click()
        val _ = page()
        app.device.waitForIdle()
        app.find(By.desc(app.string("viewer_search"))).click()
        app.find(By.clazz(EditText::class.java)).text = WORD
        app.find(By.text(app.string("viewer_search_count", 1, 1)))
    }

    private companion object {
        const val TEXT = "Rhubarb is ready"
        const val WORD = "rhubarb"

        /** The text goes this share of the page from its corner. */
        const val PLACE = 4
    }
}
