// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PrintDocument
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern
import kotlin.math.roundToInt

/**
 * A document printed from the viewer's menu, through Android's own print dialog, reaches a printer
 * ([TestPrintService]) with the pages chosen (docs/adr/0028-print.md): the original file when it can go as it is, and
 * rendered pages otherwise. The printed PDF is read with Android's own PDF renderer, as a printer would read it.
 */
@RunWith(AndroidJUnit4::class)
class PrintEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private var file: DownloadsTestFile? = null

    @Before
    fun startFresh() {
        app.clear()
        TestPrintService.clear()
    }

    @After
    fun cleanUp() {
        file?.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aPlainDocumentGoesToThePrinterAsItIs() {
        printFromViewer(PrintDocument.ASSET, range = null)
        val printed = TestPrintService.awaitDocument(JOB_TIMEOUT_MS)
        // The print dialog writes the file again with its own PDF library, so the bytes differ; the pages do not.
        assertWithMessage("The printer should get the file's own pages, not images of them").that(hasImages(printed)).isFalse()
        assertPages(printed, pages = listOf(0, 1, 2))
    }

    @Test
    fun aRangeOfAPlainDocumentHasOnlyThosePages() {
        printFromViewer(PrintDocument.ASSET, range = "2-3")
        val printed = TestPrintService.awaitDocument(JOB_TIMEOUT_MS)
        assertWithMessage("The printer should get the file's own pages, not images of them").that(hasImages(printed)).isFalse()
        assertPages(printed, pages = listOf(1, 2))
    }

    @Test
    fun anEncryptedDocumentPrintsItsPagesRendered() {
        printFromViewer(PrintDocument.ENCRYPTED_ASSET, range = "2-3")
        val printed = TestPrintService.awaitDocument(JOB_TIMEOUT_MS)
        assertWithMessage("The printer should get images of the pages").that(hasImages(printed)).isTrue()
        assertPages(printed, pages = listOf(1, 2))
    }

    /** Opens [asset] in the app, and prints it from the menu to the test printer: all pages, or the pages in [range]. */
    private fun printFromViewer(asset: String, range: String?) {
        val file = DownloadsTestFile(instrumentation, asset).also { file = it }
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_page_of", 1, PrintDocument.SIZES.size)))
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_print_menu"))).click()

        choosePrinter()
        if (range != null) choosePages(range)
        // The print button shows once the preview is ready.
        click(spooler("print_button"))
        // Before the first job to a print service, the print dialog asks whether to use it (seen on Android 9).
        app.device.wait(Until.findObject(By.res("android", "button1").pkg(SPOOLER)), SHORT_TIMEOUT_MS)?.click()
    }

    private fun choosePrinter() {
        click(spooler("destination_spinner"))
        // The list changes as printers are found, so an entry may go stale before it is tapped.
        if (app.device.wait(Until.hasObject(By.text(TestPrintService.PRINTER_NAME)), SHORT_TIMEOUT_MS)) {
            click(By.text(TestPrintService.PRINTER_NAME))
        } else {
            // A printer not used before may be only under all printers.
            click(By.text(Pattern.compile("All printers.*")))
            click(By.text(TestPrintService.PRINTER_NAME))
        }
        find(By.text(TestPrintService.PRINTER_NAME).res(SPOOLER, "title"))
    }

    private fun choosePages(range: String) {
        // The options are folded under the summary until it is opened.
        if (!app.device.hasObject(spooler("range_options_spinner"))) find(spooler("expand_collapse_handle")).click()
        click(spooler("range_options_spinner"))
        click(By.text(Pattern.compile("Range of \\d+")))
        find(spooler("page_range_edittext")).text = range
        // The keyboard may be up; the print button stays above it, so nothing presses Back, which could close the dialog.
    }

    /** Reads [pdf] as a printer does, and checks that it has the pages of [PrintDocument] at [pages], in order. */
    private fun assertPages(pdf: ByteArray, pages: List<Int>) {
        val copy = File(instrumentation.context.cacheDir, "printed.pdf").apply { writeBytes(pdf) }
        try {
            PdfRenderer(ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertEquals("Pages printed", pages.size, renderer.pageCount)
                pages.forEachIndexed { printed, index ->
                    renderer.openPage(printed).use { page ->
                        val size = PrintDocument.SIZES[index]
                        assertEquals("Width of printed page ${printed + 1}", size.width.roundToInt(), page.width)
                        assertEquals("Height of printed page ${printed + 1}", size.height.roundToInt(), page.height)
                        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        PrintDocument.assertLooksLikePage(index, bitmap.width, bitmap.height, bitmap::getPixel)
                        bitmap.recycle()
                    }
                }
            }
        } finally {
            copy.delete()
        }
    }

    /** Whether [pdf] has images, which the app's rendered pages are, and the document's own pages are not. */
    private fun hasImages(pdf: ByteArray): Boolean = pdf.toString(Charsets.ISO_8859_1).contains("/DCTDecode")

    private fun spooler(id: String): BySelector = By.res(SPOOLER, id)

    /** Taps what [selector] finds, finding it again if it changed before the tap. */
    private fun click(selector: BySelector) {
        repeat(STALE_ATTEMPTS - 1) {
            try {
                return find(selector).click()
            } catch (expected: StaleObjectException) {
                app.device.waitForIdle()
            }
        }
        find(selector).click()
    }

    private fun find(selector: BySelector): UiObject2 =
        checkNotNull(app.device.wait(Until.findObject(selector), TIMEOUT_MS)) { "Not shown: $selector" }

    private companion object {
        const val SPOOLER = "com.android.printspooler"
        const val TIMEOUT_MS = 20_000L
        const val SHORT_TIMEOUT_MS = 3_000L
        const val JOB_TIMEOUT_MS = 60_000L
        const val STALE_ATTEMPTS = 5
    }
}
