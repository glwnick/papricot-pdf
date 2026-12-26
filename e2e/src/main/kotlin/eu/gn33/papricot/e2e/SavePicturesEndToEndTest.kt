// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PagesDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Pages saved as pictures into a folder through Android's picker, and shared with another app through its share sheet
 * (docs/adr/0072-pdf-to-pictures.md). They are left where `tools/corpus/check-pictures.py` compares them with Poppler's drawing.
 */
@RunWith(AndroidJUnit4::class)
class SavePicturesEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val folder = "pictures-${System.currentTimeMillis()}"
    private val received = File(instrumentation.context.externalCacheDir, PictureReceiverActivity.FOLDER)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        received.deleteRecursively()
        // What a run before left must not pass for this one's.
        app.shell("rm -rf $FOR_HOST")
        app.shell("mkdir -p $FOR_HOST")
        app.shell("mkdir -p $DOWNLOADS/$folder")
        file = DownloadsTestFile(instrumentation, PagesDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        received.deleteRecursively()
        app.shell("rm -rf $DOWNLOADS/$folder")
        app.clear()
        app.device.pressHome()
    }

    private fun choosePages(pages: String) {
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_save_pictures"))).click()
        app.find(By.text(app.string("viewer_split_ranges"))).click()
        app.find(By.clazz(EditText::class.java)).text = pages
    }

    /** What shows [text], in the share sheet or another app. */
    private fun findElsewhere(text: String) =
        checkNotNull(app.device.wait(Until.findObject(By.text(text)), TIMEOUT_MS)) { "Not shown: $text" }

    private fun filesIn(path: String) = app.shell("ls $path").lines().filter(String::isNotBlank)

    @Test
    fun pagesAreSavedIntoAFolderAndSharedWithAnotherApp() {
        val name = file.name.removeSuffix(".pdf")
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)

        choosePages("1, 3, 5")
        app.find(By.text(app.string("viewer_pictures_png"))).click()
        app.find(By.text(app.string("viewer_pictures_save")).enabled(true)).click()
        SystemPicker(app.device).chooseFolder(folder)
        app.find(By.text(app.plural("viewer_export_done", SAVED)))
        assertThat(filesIn("$DOWNLOADS/$folder")).containsExactly("$name - 1.png", "$name - 3.png", "$name - 5.png")
        app.shell("cp -r $DOWNLOADS/$folder $FOR_HOST/saved")

        choosePages("2, 6")
        app.find(By.text(app.string("viewer_pictures_share")).enabled(true)).click()
        findElsewhere(PictureReceiverActivity.LABEL).click()
        val _ = findElsewhere(PictureReceiverActivity.received(2))
        assertThat(received.list()).asList().containsExactly("$name - 2.jpg", "$name - 6.jpg")
        app.shell("cp -r ${received.path} $FOR_HOST/shared")
        assertThat(filesIn(FOR_HOST)).containsExactly("saved", "shared")
    }

    private companion object {
        const val SAVED = 3
        const val TIMEOUT_MS = 20_000L
        const val FOR_HOST = "/data/local/tmp/papricot-page-pictures"
        const val DOWNLOADS = "/storage/emulated/0/Download"
    }
}
