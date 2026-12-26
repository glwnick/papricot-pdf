// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Bitmap
import android.graphics.Color
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PagesDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * New pages put in through the app and Android's own picker (docs/adr/0068-inserting-pages.md), after the first page each:
 * the pages of a PDF that needs a password, a picture, and a blank page; a file that is none gives none. The file saved is left
 * where `tools/corpus/check-organized.py` has other readers say what its pages show.
 */
@RunWith(AndroidJUnit4::class)
class InsertPagesEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val files = mutableListOf<DownloadsTestFile>()
    private val picture = File(instrumentation.targetContext.externalCacheDir, "picture.jpg")
    private val noPdf = File(instrumentation.targetContext.externalCacheDir, "none.pdf")

    @Before
    fun startFresh() {
        app.clear()
        // What a run before left must not pass for this one's.
        app.shell("rm -rf $FOR_HOST")
        noPdf.writeText("Only its name says PDF")
        val drawn = Bitmap.createBitmap(PICTURE_WIDTH, PICTURE_HEIGHT, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        picture.outputStream().use { check(drawn.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) }
    }

    @After
    fun cleanUp() {
        files.forEach { it.delete() }
        picture.delete()
        noPdf.delete()
        app.clear()
        app.device.pressHome()
    }

    private fun asset(name: String) = DownloadsTestFile(instrumentation, name).also(files::add)

    private fun insert(what: String, file: DownloadsTestFile? = null) {
        app.find(By.desc(app.string(what)).enabled(true)).click()
        if (file != null) SystemPicker(app.device).pick(file.name)
    }

    /** Puts it where the app offers to, after the first page, and waits until the document has [count] pages. */
    private fun confirm(count: Int) {
        app.find(By.text(app.string("viewer_insert")).enabled(true)).click()
        app.find(By.desc(app.string("viewer_page_label_of", "i", 1, count)))
        app.device.waitForIdle()
        // The pages inserted are selected; Back gives that up.
        app.find(By.desc(app.string("viewer_pages_delete")))
        app.device.pressBack()
    }

    @Test
    fun pagesOfAPdfPicturesAndBlankOnesAreInsertedAndSaved() {
        val file = asset(PagesDocument.ASSET)
        val locked = asset(SmokeDocument.PROTECTED_ASSET)
        val damaged = DownloadsTestFile(instrumentation, noPdf).also(files::add)
        val photo = DownloadsTestFile(instrumentation, picture).also(files::add)
        var pages = PagesDocument.WORDS.size

        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_organize"))).click()

        insert("viewer_insert_pdf", damaged)
        app.find(By.text(app.string("viewer_insert_damaged", damaged.name)))

        insert("viewer_insert_pdf", locked)
        app.find(By.clazz(EditText::class.java)).text = SmokeDocument.PASSWORD
        app.find(By.text(app.string("viewer_password_open")).enabled(true)).click()
        pages += SmokeDocument.PAGE_COUNT
        confirm(pages)
        insert("viewer_insert_pictures", photo)
        confirm(++pages)
        insert("viewer_insert_blank")
        confirm(++pages)

        app.find(By.desc(app.string("viewer_organize_done"))).click()
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save")).enabled(true)).click()
        app.find(By.text(app.string("viewer_saved")))

        app.shell("mkdir -p $FOR_HOST")
        app.shell("cp $DOWNLOADS/${file.name} $FOR_HOST/inserted.pdf")
        assertWithMessage("The file is on its way to the host").that(app.shell("ls $FOR_HOST").lines()).contains("inserted.pdf")
    }

    private companion object {
        const val FOR_HOST = "/data/local/tmp/papricot-inserted"
        const val DOWNLOADS = "/storage/emulated/0/Download"
        const val PICTURE_WIDTH = 300
        const val PICTURE_HEIGHT = 400
        const val QUALITY = 90
    }
}
