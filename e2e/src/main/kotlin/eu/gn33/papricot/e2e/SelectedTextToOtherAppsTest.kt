// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SearchDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A word of a real file, selected with a long press, reaches another app from Android's menu beside it
 * (docs/adr/0023-text-selection.md), and is still selected when the reader comes back.
 */
@RunWith(AndroidJUnit4::class)
class SelectedTextToOtherAppsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation, SearchDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aDictionaryLooksTheWordUp() {
        selectAWord()
        inMenu(DictionaryActivity.LABEL).click()
        find(By.text(DictionaryActivity.lookedUp(WORD, isReadOnly = true)))
        app.device.pressBack()
        app.find(By.desc(app.string("viewer_selection_start")))
    }

    @Test
    fun theWordIsShared() {
        selectAWord()
        inMenu(app.string("viewer_selection_share")).click()
        find(By.text(DictionaryActivity.LABEL)).click()
        find(By.text(DictionaryActivity.shared(WORD)))
        app.device.pressBack()
        app.find(By.desc(app.string("viewer_selection_start")))
    }

    private fun selectAWord() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(pageOne()))
        app.device.waitForIdle()
        val page = app.find(By.desc(pageOne())).visibleBounds
        val scale = page.width() / SearchDocument.fake.pages.first().size.width
        val x = page.left + (WORD_X * scale).toInt()
        val y = page.top + (WORD_Y * scale).toInt()
        app.device.swipe(x, y, x, y, LONG_PRESS_STEPS)
        app.find(By.desc(app.string("viewer_selection_start")))
    }

    private fun pageOne() = app.string("viewer_page_of", 1, SearchDocument.fake.pages.size)

    /**
     * What does not fit in the menu is behind its button for more, found by its id: its label, "More options", may be the
     * label of a button of the app's own as well.
     */
    private fun inMenu(text: String): UiObject2 {
        find(By.text(instrumentation.context.getString(android.R.string.copy)))
        app.device.waitForIdle()
        app.device.findObject(By.text(text))?.let { return it }
        find(By.res("android", "overflow")).click()
        app.device.waitForIdle()
        return find(By.text(text))
    }

    private fun find(selector: BySelector): UiObject2 =
        checkNotNull(app.device.wait(Until.findObject(selector), TIMEOUT_MS)) { "Not shown: $selector" }

    private companion object {
        const val TIMEOUT_MS = 20_000L

        /** 5 ms each. */
        const val LONG_PRESS_STEPS = 200

        /** The second word of the first page, and where it is, in points. */
        const val WORD = "cat"
        const val WORD_X = 72f
        const val WORD_Y = 52f
    }
}
