// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.AnnotationsDocument
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.PrintDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document printed from the viewer's menu, through Android's own print dialog, reaches a printer
 * ([TestPrintService]) with the pages chosen (docs/adr/0028-print.md), looking as it does in the app.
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
        val printed = printed(PrintDocument.ASSET)
        // The print dialog writes the file again with its own PDF library, so the bytes differ; the pages do not.
        assertWithMessage("The printer should get the file's own pages, not images of them").that(printed.hasImages).isFalse()
        printed.assertPages(listOf(0, 1, 2))
    }

    @Test
    fun aRangeOfAPlainDocumentHasOnlyThosePages() {
        printed(PrintDocument.ASSET, range = "2-3").assertPages(listOf(1, 2))
    }

    /** The printer cannot open the file itself, so it gets a copy without the protection. */
    @Test
    fun anEncryptedDocumentPrintsAsSharpAsAnyOther() {
        val printed = printed(PrintDocument.ENCRYPTED_ASSET, range = "2-3")
        assertWithMessage("The printer should get the document's pages, not images of them").that(printed.hasImages).isFalse()
        printed.assertPages(listOf(1, 2))
    }

    /** A printer's own reader may leave annotations out, or draw those without a look of their own in its way. */
    @Test
    fun annotationsOfAnotherAppArePrintedAsShown() {
        val page = printed(AnnotationsDocument.ASSET, pageCount = 2, annotations = "viewer_print_with").firstPage()
        val highlight = page.at(HIGHLIGHTED)
        assertWithMessage("the highlight, as #%s", Integer.toHexString(highlight)).that(Color.blue(highlight)).isLessThan(FAINT)
        assertWithMessage("dark pixels of the text box").that(page.darkIn(AnnotationsDocument.TEXT_BOX.content.bounds)).isGreaterThan(SOME)
    }

    @Test
    fun annotationsAreLeftOutIfTheReaderSaysSo() {
        val page = printed(AnnotationsDocument.ASSET, pageCount = 2, annotations = "viewer_print_without").firstPage()
        assertThat(page.at(HIGHLIGHTED)).isEqualTo(Color.WHITE)
        assertThat(page.darkIn(AnnotationsDocument.TEXT_BOX.content.bounds)).isEqualTo(0)
    }

    /** What is filled in is drawn apart from the page too. */
    @Test
    fun aFilledFormIsPrintedWithWhatIsFilledIn() {
        val page = printed(FormsDocument.ASSET, pageCount = 2).firstPage()
        assertWithMessage("dark pixels of the name").that(page.darkIn(FormsDocument.NAME.bounds)).isGreaterThan(SOME)
    }

    /**
     * Opens [asset] in the app, and prints it from the menu to the test printer: all pages, or the pages in [range]; the reader
     * says what the button named [annotations] does, if the document has any. Returns what the printer got.
     */
    private fun printed(
        asset: String,
        range: String? = null,
        pageCount: Int = PrintDocument.SIZES.size,
        annotations: String? = null,
    ): PrintedPdf {
        val file = DownloadsTestFile(instrumentation, asset).also { file = it }
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_page_of", 1, pageCount)))
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_print_menu"))).click()
        if (annotations != null) app.find(By.text(app.string(annotations))).click()
        PrintDialog(app.device).print(range)
        return PrintedPdf(TestPrintService.awaitDocument(JOB_TIMEOUT_MS), instrumentation.context.cacheDir)
    }

    private companion object {
        const val JOB_TIMEOUT_MS = 60_000L

        /** In the highlight, between its page's lines. */
        val HIGHLIGHTED = Point(190f, 90f)
        const val FAINT = 128
        const val SOME = 20
    }
}
