// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.HiddenDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Hidden data taken out of a document picked from home (docs/adr/0075-removing-hidden-data.md), which is saved and left for
 * tools/corpus/check-sanitized.py to search; opened again, only what is seen on the pages is found.
 */
@RunWith(AndroidJUnit4::class)
class HiddenDataEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation, HiddenDocument.ASSET)
        // What a run before left must not pass for this one's.
        app.shell("rm -rf $FOR_HOST")
        app.shell("mkdir -p $FOR_HOST")
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    private fun removeHiddenData() = app.scrolledTo(By.text(app.string("ui_tool_hidden"))).click()

    @Test
    fun hiddenDataLeavesTheFileOnceItIsSaved() {
        app.start()
        app.find(By.desc(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_organize")))
        removeHiddenData()
        SystemPicker(app.device).pick(file.name)
        app.find(By.text(app.string("viewer_hidden_found")))
        app.find(By.text(app.string("viewer_hidden_remove")).enabled(true)).click()
        app.find(By.text(app.string("viewer_hidden_removed")))
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save")).enabled(true)).click()
        app.find(By.text(app.string("viewer_saved")))
        app.shell("cp $DOWNLOADS/${file.name} $FOR_HOST/saved.pdf")
        assertWithMessage("The file is on its way to the host").that(app.shell("ls $FOR_HOST").lines()).contains("saved.pdf")

        app.forceStop()
        app.start()
        app.find(By.text(file.name)).click()
        app.find(By.desc(app.string("viewer_more_options")))
        // The bar is laid out again once the document is shown, and the button is another one then.
        app.device.waitForIdle()
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_organize")))
        removeHiddenData()
        app.find(By.text(app.string("viewer_hidden_links_hint")))
        for (gone in listOf("details", "scripts", "private", "versions")) {
            assertWithMessage(gone).that(app.shows(By.text(app.string("viewer_hidden_$gone")))).isFalse()
        }
    }

    private companion object {
        const val FOR_HOST = "/data/local/tmp/papricot-hidden-app"
        const val DOWNLOADS = "/storage/emulated/0/Download"
    }
}
