// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream

/**
 * Documents too large to keep as files (`PLAN.md` section 7: 5,000 pages, 1 GB), written by the tests that need them
 * straight to disk, so writing one needs no more memory than one page.
 *
 * Pages are A4 (those of a [form] narrow and tall) and say their number in large type, so a test can tell which page it sees.
 * Pages sit in a tree of [PAGES_PER_BRANCH] pages a branch, as in files from real producers, so finding a page takes a
 * walk down the tree. A [prefix] goes before the header, as some mail gateways and servers put a line there; offsets
 * count from the header, as readers take them (MuPDF's `bias`).
 */
object StressDocuments {
    /** A text document of [pages] pages, each with its number and a few lines of text, like a long book. */
    fun text(file: File, pages: Int, prefix: ByteArray = NO_PREFIX) = write(file, pages, prefix) { writer, page ->
        val lines = (0 until TEXT_LINES).joinToString("\n") { line ->
            "BT /F1 11 Tf 56 ${TEXT_TOP - line * LEADING} Td " +
                "(Line ${line + 1} of page ${page + 1}: the quick brown fox jumps over the lazy dog.) Tj ET"
        }
        writer.page(number(page) + "\n" + lines, image = null)
    }

    /**
     * A reviewed document of [pages] pages with [perPage] rectangles on each, in a column down the page, each saying which
     * one it is ("Annotation 3 on page 12") and written by one of [authors] in turn; MuPDF draws their look.
     */
    fun annotated(file: File, pages: Int, perPage: Int, authors: List<String>) = write(file, pages) { writer, page ->
        val annotations = (0 until perPage).map { index ->
            val top = A4_HEIGHT - ANNOTATION_MARGIN - index * ANNOTATION_STEP
            val author = authors[(page * perPage + index) % authors.size]
            writer.add(
                "<< /Type /Annot /Subtype /Square /Rect [$ANNOTATION_MARGIN ${top - ANNOTATION_HEIGHT} " +
                    "${A4_WIDTH - ANNOTATION_MARGIN} $top] /C [1 0 0] /T ($author) " +
                    "/Contents (Annotation ${index + 1} on page ${page + 1}) >>",
            )
        }
        writer.page(number(page), image = null, annotations = annotations)
    }

    /**
     * A form of [pages] pages with [FIELDS_PER_PAGE] empty text fields on each, in two columns, labelled "Field 3 on page
     * 12"; MuPDF draws their look, as many forms leave to the reader. Each has its colors and border as objects of
     * their own, so the document has tens of thousands, as large official forms do. The last field is the total of the
     * first page's, which a script calculates. The pages are so narrow that at a phone's width each field is 48 dp high,
     * as accessibility checks want it. Returns the object numbers of the fields, page by page.
     */
    fun form(file: File, pages: Int): List<List<Int>> {
        val fields = mutableListOf<List<Int>>()
        write(file, pages) { writer, page ->
            fields += (0 until FIELDS_PER_PAGE).map { index ->
                val left = FORM_MARGIN + index % 2 * FIELD_COLUMN
                val top = FIELDS_TOP - index / 2 * FIELD_STEP
                val look = writer.add("<< /BC [0.4 0.4 0.4] >>")
                val border = writer.add("<< /W 0.5 /S /S >>")
                val isTotal = page == pages - 1 && index == FIELDS_PER_PAGE - 1
                val number = writer.addField(
                    "<< /Type /Annot /Subtype /Widget /FT /Tx /T (p${page + 1}f${index + 1}) " +
                        "/TU (Field ${index + 1} on page ${page + 1}) " +
                        "/Rect [$left ${top - FIELD_HEIGHT} ${left + FIELD_WIDTH} $top] /DA (/Helv 9 Tf 0 g) /F 4 " +
                        "/MK $look 0 R /BS $border 0 R${if (isTotal) TOTAL else ""} >>",
                )
                if (isTotal) writer.calculated = number
                number
            }
            val title = "BT /F1 48 Tf $FORM_MARGIN ${FIELDS_TOP + FORM_MARGIN} Td (${page + 1}) Tj ET"
            writer.page(title, image = null, annotations = fields.last(), width = FORM_WIDTH, height = FORM_HEIGHT)
        }
        return fields
    }

    /** Scanned pages: JPEG images of [width] by [height] pixels. */
    class Scans(val jpegs: List<ByteArray>, val width: Int, val height: Int) {
        init {
            require(jpegs.isNotEmpty()) { "No images" }
        }
    }

    /**
     * A document of at least [bytes] bytes made of whole-page JPEG images, like a long scan: page after page takes one of
     * the [scans] in turn, each page its own copy, so the file is as large as it says and every page is read from a
     * different place in it.
     */
    fun scan(file: File, bytes: Long, scans: Scans, prefix: ByteArray = NO_PREFIX): Int {
        val jpegs = scans.jpegs
        val average = jpegs.sumOf { it.size.toLong() } / jpegs.size
        val pages = ((bytes + average - 1) / average).toInt()
        write(file, pages, prefix) { writer, page ->
            val image = writer.stream(
                jpegs[page % jpegs.size],
                "/Type /XObject /Subtype /Image /Width ${scans.width} /Height ${scans.height} /ColorSpace /DeviceRGB " +
                    "/BitsPerComponent 8 /Filter /DCTDecode",
            )
            writer.page("q $A4_WIDTH 0 0 $A4_HEIGHT 0 0 cm /Im1 Do Q\n" + number(page), image)
        }
        check(file.length() >= bytes) { "Wrote ${file.length()} bytes, wanted $bytes" }
        return pages
    }

    private fun number(page: Int) = "BT /F1 72 Tf 56 700 Td (${page + 1}) Tj ET"

    private fun write(file: File, pages: Int, prefix: ByteArray = NO_PREFIX, page: (Writer, Int) -> Unit) {
        BufferedOutputStream(file.outputStream(), BUFFER_BYTES).use { out ->
            out.write(prefix)
            val writer = Writer(out)
            writer.header()
            val catalog = writer.reserve()
            val root = writer.reserve()
            val font = writer.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
            val branches = (0 until pages step PAGES_PER_BRANCH).map { first ->
                val branch = writer.reserve()
                val kids = (first until minOf(first + PAGES_PER_BRANCH, pages)).map { index ->
                    writer.parent = branch
                    writer.font = font
                    page(writer, index)
                    writer.lastPage
                }
                val references = kids.joinToString(" ") { "$it 0 R" }
                writer.set(branch, "<< /Type /Pages /Parent $root 0 R /Count ${kids.size} /Kids [$references] >>")
                branch
            }
            writer.set(root, "<< /Type /Pages /Count $pages /Kids [${branches.joinToString(" ") { "$it 0 R" }}] >>")
            writer.set(catalog, "<< /Type /Catalog /Pages $root 0 R${writer.form()} >>")
            writer.finish(catalog)
        }
    }

    /** Writes numbered objects as they come, remembering where each starts for the cross-reference table. */
    private class Writer(private val out: OutputStream) {
        private val offsets = mutableListOf<Long>()
        private val fields = mutableListOf<Int>()
        private var position = 0L
        var parent = 0
        var font = 0

        /** The field of the form that is calculated from others. */
        var calculated = 0
        var lastPage = 0
            private set

        fun header() = text("%PDF-1.7\n%âãÏÓ\n")

        /** A number for an object written later with [set]. */
        fun reserve(): Int {
            offsets += -1L
            return offsets.size
        }

        fun set(number: Int, content: String) {
            offsets[number - 1] = position
            text("$number 0 obj\n$content\nendobj\n")
        }

        fun add(content: String): Int = reserve().also { set(it, content) }

        /** Adds a widget that is a field of the document's form. */
        fun addField(content: String): Int = add(content).also { fields += it }

        /** The form's entry in the catalog, or nothing without fields. */
        fun form(): String = if (fields.isEmpty()) {
            ""
        } else {
            " /AcroForm << /Fields [${fields.joinToString(" ") { "$it 0 R" }}] /CO [$calculated 0 R] /DA (/Helv 9 Tf 0 g) " +
                "/DR << /Font << /Helv $font 0 R >> >> >>"
        }

        fun stream(data: ByteArray, dictionary: String): Int {
            val number = reserve()
            offsets[number - 1] = position
            text("$number 0 obj\n<< $dictionary /Length ${data.size} >>\nstream\n")
            bytes(data)
            text("\nendstream\nendobj\n")
            return number
        }

        fun page(
            content: String,
            image: Int?,
            annotations: List<Int> = emptyList(),
            width: Int = A4_WIDTH,
            height: Int = A4_HEIGHT,
        ) {
            val contents = stream(content.toByteArray(Charsets.ISO_8859_1), "")
            val images = if (image == null) "" else " /XObject << /Im1 $image 0 R >>"
            val annots = if (annotations.isEmpty()) "" else " /Annots [${annotations.joinToString(" ") { "$it 0 R" }}]"
            lastPage = add(
                "<< /Type /Page /Parent $parent 0 R /MediaBox [0 0 $width $height] " +
                    "/Resources << /Font << /F1 $font 0 R >>$images >> /Contents $contents 0 R$annots >>",
            )
        }

        fun finish(catalog: Int) {
            check(offsets.none { it < 0 }) { "An object was reserved and never written" }
            val xref = position
            text("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
            offsets.forEach { text("${it.toString().padStart(OFFSET_DIGITS, '0')} 00000 n \n") }
            text("trailer\n<< /Size ${offsets.size + 1} /Root $catalog 0 R >>\nstartxref\n$xref\n%%EOF\n")
        }

        private fun text(text: String) = bytes(text.toByteArray(Charsets.ISO_8859_1))

        private fun bytes(data: ByteArray) {
            out.write(data)
            position += data.size
        }
    }

    /** What a mail gateway puts before the header; a file with it cannot be appended to (ADR 0036). */
    val GATEWAY_LINE: ByteArray = "Received: from gateway.example\n".toByteArray(Charsets.ISO_8859_1)

    private val NO_PREFIX = ByteArray(0)

    const val A4_WIDTH = 595
    const val A4_HEIGHT = 842

    /** The fields on each page of a [form]. */
    const val FIELDS_PER_PAGE = 50
    private const val PAGES_PER_BRANCH = 100
    private const val TEXT_LINES = 40
    private const val TEXT_TOP = 640
    private const val LEADING = 14
    private const val OFFSET_DIGITS = 10
    private const val ANNOTATION_MARGIN = 56
    private const val ANNOTATION_STEP = 60
    private const val ANNOTATION_HEIGHT = 40

    /** Read only, and calculated whenever a field is filled in. */
    private val TOTAL = " /Ff 1 /AA << /C << /S /JavaScript /JS (AFSimple_Calculate\\(\"SUM\", " +
        (1..FIELDS_PER_PAGE).joinToString(", ", "new Array\\(", "\\)") { "\"p1f$it\"" } + "\\);) >> >>"

    private const val FORM_WIDTH = 300
    private const val FORM_HEIGHT = 1_160
    private const val FORM_MARGIN = 14
    private const val FIELDS_TOP = 1_090
    private const val FIELD_STEP = 43
    private const val FIELD_HEIGHT = 38
    private const val FIELD_WIDTH = 130
    private const val FIELD_COLUMN = 142
    private const val BUFFER_BYTES = 1 shl 20
}
