// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.PrintDocument
import org.junit.Assert.assertEquals
import java.io.File
import kotlin.math.roundToInt

/** The [bytes] a printer got, read with Android's own PDF renderer, as a printer would, by way of a file in [folder]. */
internal class PrintedPdf(private val bytes: ByteArray, private val folder: File) {
    /** Whether there are images, which pages the app rendered are, and the test documents' own pages are not. */
    val hasImages: Boolean get() = bytes.toString(Charsets.ISO_8859_1).contains("/DCTDecode")

    /** The first page. */
    fun firstPage(): PrintedPage = read { renderer -> renderer.openPage(0).use { PrintedPage(drawn(it, SHARPER)) } }

    /** Checks that these are the pages of [PrintDocument] at [pages], in order. */
    fun assertPages(pages: List<Int>) = read { renderer ->
        assertEquals("Pages printed", pages.size, renderer.pageCount)
        pages.forEachIndexed { printed, index ->
            renderer.openPage(printed).use { page ->
                val size = PrintDocument.SIZES[index]
                assertEquals("Width of printed page ${printed + 1}", size.width.roundToInt(), page.width)
                assertEquals("Height of printed page ${printed + 1}", size.height.roundToInt(), page.height)
                val bitmap = drawn(page, sharper = 1)
                PrintDocument.assertLooksLikePage(index, bitmap.width, bitmap.height, bitmap::getPixel)
                bitmap.recycle()
            }
        }
    }

    private fun drawn(page: PdfRenderer.Page, sharper: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(page.width * sharper, page.height * sharper, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
        return bitmap
    }

    private fun <T> read(block: (PdfRenderer) -> T): T {
        val copy = File(folder, "printed.pdf").apply { writeBytes(bytes) }
        try {
            return PdfRenderer(ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)).use(block)
        } finally {
            copy.delete()
        }
    }

    /** A page, drawn [SHARPER] pixels a point. */
    class PrintedPage(private val bitmap: Bitmap) {
        fun at(point: Point): Int = bitmap.getPixel((point.x * SHARPER).toInt(), (point.y * SHARPER).toInt())

        /** How many pixels are dark in [area]. */
        fun darkIn(area: Rect): Int {
            val columns = (area.left * SHARPER).toInt()..(area.right * SHARPER).toInt()
            val rows = (area.top * SHARPER).toInt()..(area.bottom * SHARPER).toInt()
            return rows.sumOf { y -> columns.count { x -> Color.green(bitmap.getPixel(x, y)) < HALF } }
        }
    }

    private companion object {
        const val SHARPER = 2
        const val HALF = 128
    }
}
