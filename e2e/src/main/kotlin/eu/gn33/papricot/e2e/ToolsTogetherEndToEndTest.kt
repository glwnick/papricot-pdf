// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.CompressingDocument
import eu.gn33.papricot.core.testing.engine.HiddenDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Tools one after the other as people use them, each on what the one before left (docs/adr/0077-tools-together.md): pages turned, then
 * made smaller at once; files merged, made smaller and protected; hidden data removed, then protected without a save between.
 */
@RunWith(AndroidJUnit4::class)
class ToolsTogetherEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val files = mutableListOf<DownloadsTestFile>()
    private val merged = "papricot-together-${System.currentTimeMillis()}.pdf"

    @Before
    fun startFresh() = app.clear()

    @After
    fun cleanUp() {
        files.forEach { it.delete() }
        app.shell("rm -f $DOWNLOADS/$merged")
        app.clear()
        app.device.pressHome()
    }

    private fun file(asset: String): DownloadsTestFile = DownloadsTestFile(instrumentation, asset).also(files::add)

    private fun button(name: String) = app.find(By.text(app.string(name)).enabled(true))

    private fun openFromHome(file: DownloadsTestFile) {
        app.start()
        button("home_open_pdf").click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_more_options")))
    }

    /** Chooses the tool named [title] for the document on screen. */
    private fun chooseTool(title: String) {
        // The bar is laid out again once the document is shown, and the button is another one then.
        app.device.waitForIdle()
        app.find(By.desc(app.string("viewer_more_options"))).click()
        button("ui_tools").click()
        app.find(By.text(app.string("ui_tool_organize")))
        app.scrolledTo(By.text(app.string(title))).click()
    }

    private fun compress() {
        chooseTool("ui_tool_compress")
        button("viewer_save").click()
        app.find(By.textStartsWith(app.string("viewer_compress_done", "", "").trim().substringBefore("  ")))
    }

    private fun protect() {
        chooseTool("ui_tool_protect")
        app.find(By.text(app.string("viewer_protect_title")))
        for (field in app.device.findObjects(By.clazz(EditText::class.java))) field.text = PASSWORD
        button("viewer_save").click()
        app.find(By.text(app.string("viewer_protect_done")))
    }

    /** Starts the app anew and opens [name] from its list, with the password it now has. */
    private fun openAgainWithPassword(name: String) {
        app.forceStop()
        app.start()
        app.find(By.text(name)).click()
        app.find(By.clazz(EditText::class.java))
        // The dialog moves up as the keyboard comes, and its field is another one then.
        app.device.waitForIdle()
        app.find(By.clazz(EditText::class.java)).text = PASSWORD
        button("ui_password_open").click()
    }

    private fun awaitPages(count: Int) = app.find(By.desc(app.string("viewer_page_of", 1, count)))

    /** Whether the first page of [file] is wider than high in Android's own reader. */
    private fun isFirstPageWide(file: DownloadsTestFile): Boolean {
        val copy = File.createTempFile("together", ".pdf", instrumentation.targetContext.cacheDir)
        copy.writeBytes(file.bytes())
        return try {
            PdfRenderer(ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)).use { document ->
                document.openPage(0).use { it.width > it.height }
            }
        } finally {
            check(copy.delete())
        }
    }

    @Test
    fun aTurnedPageIsInTheSmallerFileWithoutASaveBefore() {
        val file = file(CompressingDocument.ASSET)
        val before = file.size()
        openFromHome(file)
        app.find(By.desc(app.string("viewer_organize"))).click()
        app.find(By.desc(app.string("viewer_organize_done")))
        app.device.waitForIdle()
        awaitPages(CompressingDocument.PAGE_COUNT).click()
        app.find(By.desc(app.string("viewer_pages_rotate")).enabled(true)).click()
        app.find(By.desc(app.string("viewer_undo")).enabled(true))
        app.find(By.desc(app.string("viewer_organize_done"))).click()

        compress()
        awaitPages(CompressingDocument.PAGE_COUNT)
        assertThat(file.size()).isLessThan(before / 2)
        assertWithMessage("The first page is on its side").that(isFirstPageWide(file)).isTrue()
    }

    @Test
    fun mergedFilesAreMadeSmallerAndProtected() {
        val (first, second) = List(2) { file(CompressingDocument.ASSET) }
        app.start()
        app.find(By.desc(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_merge"))).click()
        SystemPicker(app.device).pick(first.name)
        app.find(By.text(first.name))
        app.find(By.text(app.string("merge_add"))).click()
        SystemPicker(app.device).pick(second.name)
        app.find(By.text(second.name))
        button("merge_action").click()
        SystemPicker(app.device).create(merged)
        awaitPages(2 * CompressingDocument.PAGE_COUNT)

        compress()
        awaitPages(2 * CompressingDocument.PAGE_COUNT)
        protect()
        awaitPages(2 * CompressingDocument.PAGE_COUNT)
        openAgainWithPassword(merged)
        awaitPages(2 * CompressingDocument.PAGE_COUNT)
    }

    @Test
    fun hiddenDataIsGoneFromAFileProtectedWithoutASaveBefore() {
        val file = file(HiddenDocument.ASSET)
        openFromHome(file)
        chooseTool("ui_tool_hidden")
        app.find(By.text(app.string("viewer_hidden_found")))
        button("viewer_hidden_remove").click()
        app.find(By.text(app.string("viewer_hidden_removed")))
        protect()

        openAgainWithPassword(file.name)
        app.find(By.desc(app.string("viewer_more_options")))
        chooseTool("ui_tool_hidden")
        app.find(By.text(app.string("viewer_hidden_links_hint")))
        for (gone in listOf("details", "scripts", "private", "versions")) {
            assertWithMessage(gone).that(app.shows(By.text(app.string("viewer_hidden_$gone")))).isFalse()
        }
    }

    private companion object {
        const val PASSWORD = "Rhubarb,7421"
        const val DOWNLOADS = "/storage/emulated/0/Download"
    }
}
