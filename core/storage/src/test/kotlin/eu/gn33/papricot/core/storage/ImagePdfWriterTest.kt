// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream

class ImagePdfWriterTest {
    private fun write(block: ImagePdfWriter.() -> Unit): String {
        val out = ByteArrayOutputStream()
        ImagePdfWriter(out).apply(block).finish()
        return out.toString(Charsets.ISO_8859_1.name())
    }

    @Test
    fun theCrossReferenceTablePointsAtEveryObject() {
        val pdf = write {
            beginPage(612f, 792f)
            image(PdfImage(byteArrayOf(-1, -40, 1, 2, -1, -39), 10, 20), 0f, 0f, 612f, 396.5f)
            image(PdfImage(byteArrayOf(-1, -40, 3, -1, -39), 10, 20), 0f, 396f, 612f, 396f)
            endPage()
            beginPage(842f, 595.276f)
            endPage()
        }
        assertThat(pdf).startsWith("%PDF-1.4\n%âãÏÓ\n")
        assertThat(pdf).endsWith("%%EOF\n")
        val startXref = Regex("startxref\n(\\d+)\n").find(pdf)!!.groupValues[1].toInt()
        assertThat(pdf.substring(startXref)).startsWith("xref\n0 9\n0000000000 65535 f \n")
        val offsets = Regex("(\\d{10}) 00000 n \n").findAll(pdf.substring(startXref)).map { it.groupValues[1].toInt() }.toList()
        assertThat(offsets).hasSize(8)
        offsets.forEachIndexed { index, offset -> assertThat(pdf.substring(offset)).startsWith("${index + 1} 0 obj\n") }
        assertThat(pdf).contains("trailer\n<< /Size 9 /Root 1 0 R >>")
        assertThat(pdf).contains("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>")
        assertThat(pdf).contains("2 0 obj\n<< /Type /Pages /Kids [6 0 R 8 0 R] /Count 2 >>")
    }

    @Test
    fun imagesArePlacedFromTheTopOfThePage() {
        val pdf = write {
            beginPage(612f, 792f)
            image(PdfImage(byteArrayOf(-1, -40, -1, -39), 2550, 1569), 0f, 0f, 612f, 376.56f)
            image(PdfImage(byteArrayOf(-1, -40, -1, -39), 2550, 164), 0f, 752.64f, 612f, 39.36f)
            endPage()
        }
        assertThat(pdf).contains(
            "3 0 obj\n<< /Type /XObject /Subtype /Image /Width 2550 /Height 1569 /ColorSpace /DeviceRGB /BitsPerComponent 8 " +
                "/Filter /DCTDecode /Length 4 >>\nstream\nÿØÿÙ\nendstream\nendobj\n",
        )
        assertThat(pdf).contains("q 612 0 0 376.56 0 415.44 cm /Im3 Do Q\nq 612 0 0 39.36 0 0 cm /Im4 Do Q\n")
        assertThat(pdf).contains("/MediaBox [0 0 612 792] /Resources << /XObject << /Im3 3 0 R /Im4 4 0 R >> >> /Contents 5 0 R")
    }

    @Test
    fun anImageKeepsItsColorsAndIsDrawnTurned() {
        val gray = PdfImage(byteArrayOf(7), 30, 20, colors = ImageColors(1, byteArrayOf(9, 9)), turn = PictureTurn.Right)
        val pdf = write {
            beginPage(100f, 200f)
            image(gray, 10f, 20f, 40f, 60f)
            endPage()
        }
        assertThat(pdf).contains("3 0 obj\n<< /N 1 /Alternate /DeviceGray /Length 2 >>")
        assertThat(pdf).contains("4 0 obj\n<< /Type /XObject /Subtype /Image /Width 30 /Height 20 /ColorSpace [/ICCBased 3 0 R] ")
        assertThat(pdf).contains("q 0 -60 40 0 10 180 cm /Im4 Do Q\n")
    }

    @Test
    fun numbersAreWrittenAsPdfReadsThem() {
        assertThat(ImagePdfWriter.number(612f)).isEqualTo("612")
        assertThat(ImagePdfWriter.number(595.276f)).isEqualTo("595.276")
        assertThat(ImagePdfWriter.number(1e-7f)).isEqualTo("0")
        assertThat(ImagePdfWriter.number(-0f)).isEqualTo("0")
        assertThat(ImagePdfWriter.number(14400f)).isEqualTo("14400")
        assertThat(ImagePdfWriter.number(1e7f)).isEqualTo("10000000")
    }

    @Test
    fun pagesAreWrittenInOrder() {
        val writer = ImagePdfWriter(ByteArrayOutputStream())
        assertThrows(IllegalStateException::class.java) { writer.endPage() }
        writer.beginPage(100f, 100f)
        assertThrows(IllegalStateException::class.java) { writer.beginPage(100f, 100f) }
        assertThrows(IllegalStateException::class.java) { writer.finish() }
        writer.endPage()
        writer.finish()
        assertThrows(IllegalStateException::class.java) { writer.beginPage(100f, 100f) }
    }
}
