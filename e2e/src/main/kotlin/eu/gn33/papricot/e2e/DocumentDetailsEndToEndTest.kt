// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PagesDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The tools reached from home, and with one of them the details of a document changed (docs/adr/0073-tools-and-document-details.md):
 * of one that says them only in its document information, and of one that says them in XMP too. The files are left where
 * `tools/corpus/check-details.py` has other readers say what they read in them.
 */
@RunWith(AndroidJUnit4::class)
class DocumentDetailsEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() = app.clear()

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    private fun changeDetailsOf(asset: String, savedAs: String) {
        file = DownloadsTestFile(instrumentation, asset)
        // What a run before left must not pass for this one's.
        app.shell("mkdir -p $FOR_HOST")
        app.shell("rm -f $FOR_HOST/$savedAs")
        app.start()
        app.find(By.desc(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_organize")))
        app.scrolledTo(By.text(app.string("ui_tool_details"))).click()
        SystemPicker(app.device).pick(file.name)

        app.find(By.text(app.string("viewer_details_title")))
        app.find(By.text(app.string("viewer_details_change")).enabled(true))
        for ((index, text) in DETAILS.withIndex()) app.device.findObjects(By.clazz(EditText::class.java))[index].text = text
        app.find(By.text(app.string("viewer_details_change"))).click()
        app.find(By.text(app.string("viewer_details_changed")))
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save")).enabled(true)).click()
        app.find(By.text(app.string("viewer_saved")))
        app.shell("cp $DOWNLOADS/${file.name} $FOR_HOST/$savedAs")
        assertWithMessage("The file is on its way to the host").that(app.shell("ls $FOR_HOST").lines()).contains(savedAs)
    }

    @Test
    fun detailsOfAPlainDocumentAreChangedFromHomeAndReadBack() {
        changeDetailsOf(PagesDocument.ASSET, "information.pdf")

        // Opened again, the document says so itself, and the tool it was picked for does not start by itself.
        app.forceStop()
        app.start()
        app.find(By.text(file.name)).click()
        app.find(By.text(app.string("viewer_page_label_of", "i", 1, PagesDocument.WORDS.size)))
        app.device.waitForIdle()
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_properties_menu"))).click()
        app.find(By.text(DETAILS.first()))
        assertThat(app.device.hasObject(By.text(app.string("viewer_details_title")))).isFalse()
    }

    @Test
    fun detailsOfADocumentWithXmpAreChangedInBothPlaces() = changeDetailsOf(SmokeDocument.ASSET, "xmp.pdf")

    private companion object {
        const val FOR_HOST = "/data/local/tmp/papricot-details"
        const val DOWNLOADS = "/storage/emulated/0/Download"

        /** Title, author, subject and keywords, as `check-details.py` expects them: right to left, emoji and what XML escapes. */
        val DETAILS = listOf("דוח שנתי 📚 2026", "Zoë O’Brien & <נועה>", "ملخص \"الأرقام\"", "report, תקציב, 予算")
    }
}
