// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PagesDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document split into files of a folder, and pages of it extracted into one, through Android's own pickers
 * (docs/adr/0069-extracting-and-splitting.md). The files are left where `tools/corpus/check-organized.py` has other readers say
 * which pages they have: "parts" has three files of up to three pages and two of the pages named, and "extracted.pdf" the first
 * page and the third.
 */
@RunWith(AndroidJUnit4::class)
class SplitDocumentEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val folder = "split-${System.currentTimeMillis()}"
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        // What a run before left must not pass for this one's.
        app.shell("rm -rf $FOR_HOST")
        app.shell("mkdir -p $FOR_HOST")
        app.shell("mkdir -p $DOWNLOADS/$folder")
        file = DownloadsTestFile(instrumentation, PagesDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.shell("rm -rf $DOWNLOADS/$folder")
        app.clear()
        app.device.pressHome()
    }

    private val name get() = file.name.removeSuffix(".pdf")

    private fun split(choose: () -> Unit) {
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_split"))).click()
        choose()
        app.find(By.text(app.string("viewer_split_choose_folder")).enabled(true)).click()
        SystemPicker(app.device).chooseFolder(folder)
    }

    private fun filesIn(path: String) = app.shell("ls $path").lines().filter(String::isNotBlank)

    @Test
    fun aDocumentIsSplitAndPagesAreExtractedThroughAndroidsPickers() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)

        split { app.find(By.clazz(EditText::class.java)).text = "3" }
        app.find(By.text(app.plural("viewer_export_done", THREE)))
        assertThat(filesIn("$DOWNLOADS/$folder")).containsExactly("$name - 1-3.pdf", "$name - 4-6.pdf", "$name - 7.pdf")

        split {
            app.find(By.text(app.string("viewer_split_ranges"))).click()
            app.find(By.clazz(EditText::class.java)).text = "2, 5-7"
        }
        app.find(By.text(app.plural("viewer_export_done", 2)))
        assertThat(filesIn("$DOWNLOADS/$folder")).containsAtLeast("$name - 2.pdf", "$name - 5-7.pdf")

        app.find(By.desc(app.string("viewer_organize"))).click()
        for ((label, number) in listOf("i" to 1, "1" to THREE)) {
            app.find(By.desc(app.string("viewer_page_label_of", label, number, PagesDocument.WORDS.size))).click()
        }
        app.find(By.desc(app.string("viewer_pages_extract")).enabled(true)).click()
        SystemPicker(app.device).create("$folder.pdf")
        app.find(By.text(app.string("viewer_export_one_done")))

        app.shell("cp $DOWNLOADS/$folder.pdf $FOR_HOST/extracted.pdf")
        app.shell("rm $DOWNLOADS/$folder.pdf")
        app.shell("cp -r $DOWNLOADS/$folder $FOR_HOST/$PARTS")
        assertThat(filesIn(FOR_HOST)).containsExactly(PARTS, "extracted.pdf")
    }

    private companion object {
        const val FOR_HOST = "/data/local/tmp/papricot-split"
        const val DOWNLOADS = "/storage/emulated/0/Download"
        const val PARTS = "parts"
        const val THREE = 3
    }
}
