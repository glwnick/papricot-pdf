// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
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
import java.io.File

/**
 * Files another app shares together, merged through the share sheet and Android's own picker (docs/adr/0070-merging.md): a PDF, a
 * picture and a PDF that needs a password. The new document is left where `tools/corpus/check-organized.py` has other readers
 * say what its pages show.
 */
@RunWith(AndroidJUnit4::class)
class MergeFilesEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val name = "merged-${System.currentTimeMillis()}.pdf"

    @Before
    fun startFresh() = app.clear()

    @After
    fun cleanUp() {
        app.shell("rm -f $DOWNLOADS/$name")
        app.clear()
        app.device.pressHome()
    }

    /** Shares the files as another app does, and has the reader choose this one in Android's share sheet. */
    private fun share(vararg names: String) {
        val uris = names.map(LendingProvider::uri)
        val type = if (names.all { it.endsWith(LendingProvider.PICTURE) }) "image/*" else "*/*"
        val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList<Uri>(uris))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // As the compatibility library's ShareCompat does, so Android lends every one of them.
        send.clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        val sheet = Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        instrumentation.context.startActivity(sheet)
        val target = app.device.wait(Until.findObject(By.text(APP_NAME)), TIMEOUT_MS)
        checkNotNull(target) { "The share sheet does not offer the app" }.click()
    }

    @Test
    fun filesSharedTogetherBecomeOneDocument() {
        // What a run before left must not pass for this one's.
        app.shell("rm -rf $FOR_HOST")
        share(LendingProvider.PAGES, "blue${LendingProvider.PICTURE}", LendingProvider.PROTECTED)
        app.find(By.clazz(EditText::class.java)).text = SmokeDocument.PASSWORD
        app.find(By.text(app.string("ui_password_open")).enabled(true)).click()

        app.find(By.desc(app.string("merge_move", LendingProvider.PROTECTED))).click()
        app.find(By.text(app.string("merge_move_top"))).click()
        app.find(By.text(app.string("merge_action")).enabled(true)).click()
        SystemPicker(app.device).create(name)

        // The new document opens in place of the list, and going back leaves for the app that shared the files.
        val count = SmokeDocument.PAGE_COUNT + PagesDocument.WORDS.size + 1
        app.find(By.desc(app.string("viewer_page_of", 1, count)))
        app.find(By.text(name))
        assertThat(app.shows(By.text(app.string("merge_title")))).isFalse()
        app.shell("mkdir -p $FOR_HOST")
        app.shell("cp $DOWNLOADS/$name $FOR_HOST/merged.pdf")
        assertWithMessage("The file is on its way to the host").that(app.shell("ls $FOR_HOST").lines()).contains("merged.pdf")
        app.device.pressBack()
        assertThat(app.device.wait(Until.gone(By.pkg(PACKAGE)), TIMEOUT_MS)).isTrue()
    }

    @Test
    fun sharedPicturesBecomePagesOfTheirShape() {
        app.shell("rm -rf $PICTURES_FOR_HOST")
        share("one${LendingProvider.PICTURE}", "two${LendingProvider.PICTURE}")
        app.find(By.text(app.string("pictures_pages"))).click()
        app.find(By.text(app.string("pictures_size_picture"))).click()
        app.find(By.text(app.string("pictures_done"))).click()
        app.find(By.text(app.string("pictures_action")).enabled(true)).click()
        SystemPicker(app.device).create(name)
        app.find(By.desc(app.string("viewer_page_of", 1, 2)))
        app.shell("mkdir -p $PICTURES_FOR_HOST")
        app.shell("cp $DOWNLOADS/$name $PICTURES_FOR_HOST/pictures.pdf")
        assertWithMessage("The file is on its way to the host").that(app.shell("ls $PICTURES_FOR_HOST").lines()).contains("pictures.pdf")
    }

    @Test
    fun filesAreChosenFromHome() {
        val files = List(2) { DownloadsTestFile(instrumentation, SmokeDocument.ASSET) }
        try {
            app.start()
            app.find(By.desc(app.string("ui_tools"))).click()
            app.find(By.text(app.string("ui_tool_merge"))).click()
            // Android's picker opens by itself; giving it up shows what the screen is for.
            SystemPicker(app.device).pick(files.first().name)
            app.find(By.text(files.first().name))
            app.find(By.text(app.string("merge_add"))).click()
            SystemPicker(app.device).pick(files.last().name)
            app.find(By.text(files.last().name))
            app.find(By.text(app.string("merge_action")).enabled(true)).click()
            SystemPicker(app.device).create(name)
            app.find(By.desc(app.string("viewer_page_of", 1, SmokeDocument.PAGE_COUNT * 2)))
            // Back to the tools, where it began, and from there home, which lists it.
            app.device.pressBack()
            app.find(By.text(app.string("ui_tool_details")))
            app.device.pressBack()
            app.find(By.text(name))
        } finally {
            files.forEach { it.delete() }
        }
    }

    @Test
    fun aPictureIsChosenFromHome() {
        val picture = File(instrumentation.targetContext.externalCacheDir, "photo.jpg")
        val drawn = Bitmap.createBitmap(PICTURE_SIDE, PICTURE_SIDE, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        picture.outputStream().use { check(drawn.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)) }
        val photo = DownloadsTestFile(instrumentation, picture)
        try {
            app.start()
            app.find(By.desc(app.string("ui_tools"))).click()
            app.find(By.text(app.string("ui_tool_pictures"))).click()
            SystemPicker(app.device).pick(photo.name)
            app.find(By.text(photo.name))
            app.find(By.text(app.string("pictures_action")).enabled(true)).click()
            SystemPicker(app.device).create(name)
            app.find(By.desc(app.string("viewer_page_of", 1, 1)))
        } finally {
            photo.delete()
            picture.delete()
        }
    }

    private companion object {
        const val PICTURE_SIDE = 400
        const val QUALITY = 90
        const val FOR_HOST = "/data/local/tmp/papricot-merged"
        const val PICTURES_FOR_HOST = "/data/local/tmp/papricot-pictures"
        const val DOWNLOADS = "/storage/emulated/0/Download"
        const val APP_NAME = "Papricot PDF"
        const val PACKAGE = "eu.gn33.papricot"
        const val TIMEOUT_MS = 20_000L
    }
}
