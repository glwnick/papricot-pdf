// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.api.CompressionLevel
import kotlin.math.ceil

/** A picture of a document, [length] bytes long, with [width] times [height] pixels, [shown] this large at most. */
internal data class Picture(
    val number: Int,
    val length: Long,
    val width: Int,
    val height: Int,
    val shown: ShownSize,
    /** How its samples are coded and how many colors they have; pictures alike in this get smaller alike. */
    val kind: String,
    /** Whether it has one filter: MuPDF packs those with none when it writes, and takes away some around another. */
    val isPacked: Boolean,
) {
    val pixels: Long get() = width.toLong() * height

    /** How many pixels a side keeps at [level], as a share of those it has: all of them, or enough for how large it is shown. */
    fun scaleAt(level: CompressionLevel): Double = neededAt(level).let { if (it < WORTH_SHRINKING) it else 1.0 }

    /** How many pixels a side needs at [level] for how large it is shown, as a share of those it has. */
    private fun neededAt(level: CompressionLevel): Double {
        val perPoint = level.pixelsPerInch / POINTS_PER_INCH
        return maxOf(shown.width * perPoint / width, shown.height * perPoint / height)
    }

    /** The JPEG quality at [level], 0 for none. What a low one spoils in a picture shown much enlarged is enlarged with it. */
    private fun qualityAt(level: CompressionLevel): Int = when {
        level.quality == 0 || shown == ShownSize.Unknown -> level.quality
        neededAt(level) > ENLARGED -> maxOf(level.quality, QUALITY_ENLARGED)
        else -> level.quality
    }

    /** Encodes it in [document] for [level]; returns its new length, or null if it stays as it is. It changes only if [replace]. */
    fun encode(document: PDFDocument, level: CompressionLevel, replace: Boolean): Long? {
        val scale = scaleAt(level)
        val (newWidth, newHeight) = listOf(width, height).map { ceil(it * scale).toInt() }
        val length = if (replace) {
            NativeCompression.encodePicture(document, number, newWidth, newHeight, qualityAt(level))
        } else {
            NativeCompression.measurePicture(document, number, newWidth, newHeight, qualityAt(level))
        }
        return length.takeIf { it > 0 }
    }

    private companion object {
        const val POINTS_PER_INCH = 72.0

        /** Pictures only a little too large would lose more sharpness than bytes. */
        const val WORTH_SHRINKING = 0.8

        /** A picture is shown much enlarged with fewer than a third of the pixels a side should have. */
        const val ENLARGED = 3.0
        const val QUALITY_ENLARGED = 90
    }
}

/** How many pixels a picture needs for each inch it is shown on. */
private val CompressionLevel.pixelsPerInch: Double
    get() = when (this) {
        CompressionLevel.Lossless -> Double.POSITIVE_INFINITY
        CompressionLevel.Balanced -> 150.0
        CompressionLevel.Smallest -> 100.0
    }

/** JPEG quality, 0 for none. */
private val CompressionLevel.quality: Int
    get() = when (this) {
        CompressionLevel.Lossless -> 0
        CompressionLevel.Balanced -> 75
        CompressionLevel.Smallest -> 50
    }

internal object DocumentPictures {
    /** Every picture of [document], and every mask of one, which is shown as large as what it masks. */
    fun read(document: PDFDocument, sizes: Map<Int, ShownSize>): List<Picture> {
        val numbers = mutableListOf<Int>()
        document.forEachReachable { number, text -> if ("/Subtype/Image" in text) numbers += number }
        val shown = HashMap(sizes)
        for (number in numbers) {
            val size = sizes[number] ?: continue
            document.newIndirect(number, 0).using { picture ->
                for (key in MASKS) {
                    picture.get(key).using { mask ->
                        if (mask.isStream) shown.merge(mask.asIndirect(), size, ShownSize::orLarger)
                    }
                }
            }
        }
        return numbers.mapNotNull { number ->
            document.newIndirect(number, 0).using { pictureOf(number, it, shown[number] ?: ShownSize.Unknown) }
        }
    }

    private fun pictureOf(number: Int, picture: PDFObject, shown: ShownSize): Picture? {
        if (!picture.isStream) return null
        val width = picture.integer("Width")
        val height = picture.integer("Height")
        val length = picture.integer("Length")
        if (width <= 0 || height <= 0 || length <= 0) return null
        val kind = listOf("Filter", "BitsPerComponent", "ColorSpace").joinToString { key ->
            picture.get(key).using { if (it.isNull) "" else it.toString(true, true) }
        }
        return Picture(
            number,
            length.toLong(),
            width,
            height,
            shown,
            kind,
            isPacked = picture.get("Filter").using { it.isName || it.size() == 1 }
        )
    }

    private fun PDFObject.integer(key: String): Int = get(key).using { if (it.isNumber) it.asInteger() else 0 }

    private val MASKS = listOf("SMask", "Mask")
}
