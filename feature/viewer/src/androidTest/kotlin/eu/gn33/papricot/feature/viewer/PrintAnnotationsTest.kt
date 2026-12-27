// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeBox
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Printing with annotations or without, and pages that have to be rendered for it (docs/adr/0028-print.md). */
@RunWith(AndroidJUnit4::class)
class PrintAnnotationsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun theReaderSaysWhetherAnnotationsArePrinted() {
        val answers = mutableListOf<Boolean?>()
        composeRule.setContent {
            PapricotTheme { PrintAnnotationsDialog(dismiss = { answers += null }) { annotations -> answers += annotations } }
        }
        composeRule.onNodeWithText(context.getString(R.string.viewer_print_annotations_text)).assertIsDisplayed()
        for (button in listOf(R.string.viewer_print_with, R.string.viewer_print_without, R.string.viewer_cancel)) {
            composeRule.onNodeWithText(context.getString(button)).performClick()
        }
        composeRule.runOnIdle { assertThat(answers).containsExactly(true, false, null).inOrder() }
    }

    /** Where no copy can be made for the printer, as there is no room for one, it gets images of the pages, which Android reads. */
    @Test
    fun renderedPagesAreAPdfAndroidReads() = runBlocking<Unit> {
        val folder = File(context.cacheDir, "print-test").apply { mkdirs() }
        val engine = FakeDocumentEngine()
        val black = FakeBox(Rect(0f, 396f, 612f, 792f), Color.BLACK)
        val page = FakePage(size = PageSize(612f, 792f), boxes = listOf(black))
        val printed = File(folder, "printed.pdf")
        try {
            engine.openOrFail(FakeDocument(listOf(FakePage(), page)).asSource("report.pdf")).use { session ->
                val files = PrintFiles(MemoryFiles(folder).apply { failNewFiles = true }, Dispatchers.IO)
                val print = DocumentPrints("report.pdf", session, original = null, files, JpegStripEncoder).job()
                printed.outputStream().use { assertThat(print.write(listOf(1..1), null, dpi = 150, it)).containsExactly(1..1) }
                print.close()
            }
            PdfRenderer(ParcelFileDescriptor.open(printed, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertThat(renderer.pageCount).isEqualTo(1)
                renderer.openPage(0).use { drawn ->
                    assertThat(drawn.width to drawn.height).isEqualTo(612 to 792)
                    val bitmap = createBitmap(drawn.width, drawn.height).apply { eraseColor(Color.WHITE) }
                    drawn.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    assertThat(Color.red(bitmap.getPixel(306, 100))).isGreaterThan(250)
                    assertThat(Color.red(bitmap.getPixel(306, 700))).isLessThan(5)
                }
            }
        } finally {
            folder.deleteRecursively()
        }
    }
}
