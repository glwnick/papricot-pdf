// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.OutputStream
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Writes a PDF whose pages are images, for printing rendered pages (docs/adr/0028-print.md) and for pages made of pictures
 * (docs/adr/0068-inserting-pages.md): each image goes to [output] as soon as it is added, so a long document never collects
 * in memory. Pages are added with [beginPage], [image] and [endPage], in order; [finish] writes the page tree and the
 * file's end, and does not close [output]. Not thread-safe.
 */
class ImagePdfWriter(output: OutputStream) {
    private val out = CountingStream(output)

    /** Each object's offset in the file, by object number - 1. Objects 1 and 2, the catalog and the page tree, come last. */
    private val offsets = mutableListOf<Long>(-1, -1)
    private val pages = mutableListOf<Int>()
    private var page: OpenPage? = null
    private var finished = false

    init {
        // A comment with bytes above 127 tells programs that move files that this one is binary.
        out.write(HEADER)
    }

    /** Starts a page of [width] by [height] points. */
    fun beginPage(width: Float, height: Float) {
        check(!finished && page == null) { "A page is open, or the file is finished" }
        require(width.isFinite() && width > 0f && height.isFinite() && height > 0f) { "Not a page size: $width x $height" }
        page = OpenPage(width, height)
    }

    /**
     * Draws [image] on the open page in the rectangle of [width] by [height] points whose top left corner is [left],
     * [top] from the page's top left corner. Later images cover earlier ones.
     */
    fun image(image: PdfImage, left: Float, top: Float, width: Float, height: Float) {
        val open = checkNotNull(page) { "No page is open" }
        val colors = image.colors
        val plain = if (colors.components == 1) "/DeviceGray" else "/DeviceRGB"
        val space = colors.profile?.let { "[/ICCBased ${stream("/N ${colors.components} /Alternate $plain", it)} 0 R]" } ?: plain
        val id = stream(
            "/Type /XObject /Subtype /Image /Width ${image.width} /Height ${image.height} /ColorSpace $space /BitsPerComponent 8 " +
                image.encoding.entries(image),
            image.bytes,
        )
        open.images += id
        val place = matrixOf(image.turn, left, open.height - top - height, width, height).joinToString(" ", transform = ::number)
        open.content.append("q $place cm /Im$id Do Q\n")
    }

    /** Writes [bytes] as a stream with [entries] of its dictionary, and returns its number. */
    private fun stream(entries: String, bytes: ByteArray): Int {
        val number = startObject()
        out.write("<< $entries /Length ${bytes.size} >>\nstream\n")
        out.write(bytes)
        out.write("\nendstream\nendobj\n")
        return number
    }

    /** Ends the open page. */
    fun endPage() {
        val open = checkNotNull(page) { "No page is open" }
        val contentNumber = stream("", open.content.toString().toByteArray(Charsets.US_ASCII))
        val xObjects = open.images.joinToString(" ") { "/Im$it $it 0 R" }
        val pageNumber = startObject()
        out.write(
            "<< /Type /Page /Parent $PAGE_TREE 0 R /MediaBox [0 0 ${number(open.width)} ${number(open.height)}] " +
                "/Resources << /XObject << $xObjects >> >> /Contents $contentNumber 0 R >>\nendobj\n",
        )
        pages += pageNumber
        page = null
    }

    /** Writes the page tree, the catalog and the cross-reference table; the file is complete after it. */
    fun finish() {
        check(!finished && page == null) { "A page is open, or the file is finished" }
        finished = true
        startObject(PAGE_TREE)
        out.write("<< /Type /Pages /Kids [${pages.joinToString(" ") { "$it 0 R" }}] /Count ${pages.size} >>\nendobj\n")
        startObject(CATALOG)
        out.write("<< /Type /Catalog /Pages $PAGE_TREE 0 R >>\nendobj\n")
        val table = out.count
        val xref = StringBuilder("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) xref.append(offset.toString().padStart(OFFSET_DIGITS, '0')).append(" 00000 n \n")
        xref.append("trailer\n<< /Size ${offsets.size + 1} /Root $CATALOG 0 R >>\nstartxref\n$table\n%%EOF\n")
        out.write(xref.toString())
        out.flush()
    }

    /** Starts the next new object, or object [number] reserved before, and returns its number. */
    private fun startObject(number: Int = offsets.size + 1): Int {
        if (number > offsets.size) offsets += out.count else offsets[number - 1] = out.count
        out.write("$number 0 obj\n")
        return number
    }

    private class OpenPage(val width: Float, val height: Float) {
        val images = mutableListOf<Int>()
        val content = StringBuilder()
    }

    /** Counts the bytes written, for the cross-reference table. */
    private class CountingStream(private val target: OutputStream) {
        var count = 0L
            private set

        fun write(text: String) = write(text.toByteArray(Charsets.US_ASCII))

        fun write(bytes: ByteArray) {
            target.write(bytes)
            count += bytes.size
        }

        fun flush() = target.flush()
    }

    companion object {
        private const val CATALOG = 1
        private const val PAGE_TREE = 2
        private const val OFFSET_DIGITS = 10
        private const val DECIMALS = 4
        private val HEADER = "%PDF-1.4\n%".toByteArray(Charsets.US_ASCII) + byteArrayOf(-30, -29, -49, -45, '\n'.code.toByte())

        /**
         * What draws an image of one by one, [turn]ed, in the box of [width] by [height] whose lower left corner is at [x], [y]:
         * the corner its first column and last row meet in, and the ways its rows and columns go, as EXIF has them.
         */
        internal fun matrixOf(turn: PictureTurn, x: Float, y: Float, width: Float, height: Float): List<Float> {
            val right = x + width
            val top = y + height
            return when (turn) {
                PictureTurn.None -> listOf(width, 0f, 0f, height, x, y)
                PictureTurn.Mirrored -> listOf(-width, 0f, 0f, height, right, y)
                PictureTurn.HalfTurn -> listOf(-width, 0f, 0f, -height, right, top)
                PictureTurn.UpsideDownMirrored -> listOf(width, 0f, 0f, -height, x, top)
                PictureTurn.MirroredLeft -> listOf(0f, -height, -width, 0f, right, top)
                PictureTurn.Right -> listOf(0f, -height, width, 0f, x, top)
                PictureTurn.MirroredRight -> listOf(0f, height, width, 0f, x, y)
                PictureTurn.Left -> listOf(0f, height, -width, 0f, right, y)
            }
        }

        /** A PDF number: no exponent, at most [DECIMALS] decimals, no trailing zeros, the same in every locale. */
        internal fun number(value: Float): String {
            require(value.isFinite()) { "Not a number: $value" }
            return BigDecimal(value.toDouble()).setScale(DECIMALS, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
    }
}

/**
 * What the pixels of an image are: [components] of 8 bits (gray, or red, green and blue), and what they look like by
 * [profile], if it says.
 */
class ImageColors(val components: Int, val profile: ByteArray? = null)

/** An image of [width] by [height] pixels of [colors], whose [bytes] are [encoding]d; [turn] is how it is to be drawn. */
class PdfImage(
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val encoding: Encoding = Encoding.Jpeg,
    val colors: ImageColors = ImageColors(components = 3),
    val turn: PictureTurn = PictureTurn.None,
) {
    init {
        require(width > 0 && height > 0) { "Empty image: $width x $height" }
    }

    enum class Encoding(internal val entries: (PdfImage) -> String) {
        Jpeg({ "/Filter /DCTDecode" }),

        /** Without loss, each row filtered first as PNG does it. */
        Filtered({
            "/Filter /FlateDecode /DecodeParms << /Predictor 15 /Colors ${it.colors.components} /BitsPerComponent 8 /Columns ${it.width} >>"
        }),
    }
}
