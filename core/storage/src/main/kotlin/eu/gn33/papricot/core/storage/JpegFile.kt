// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** How a picture must be turned to be seen as it was taken, in the order of EXIF's orientations, from 1. */
enum class PictureTurn(val swapsSides: Boolean) {
    None(false),
    Mirrored(false),
    HalfTurn(false),
    UpsideDownMirrored(false),
    MirroredLeft(true),
    Right(true),
    MirroredRight(true),
    Left(true),
}

/**
 * A JPEG file taken apart: [data] is a JPEG with the same picture, bit for bit, and nothing else that was in the file, such
 * as where it was taken, by whom, a smaller picture or a film after it.
 */
class JpegFile private constructor(
    val data: ByteArray,
    val width: Int,
    val height: Int,
    val colors: ImageColors,
    val turn: PictureTurn,
) {
    /** Reads the segments of [file] one after another. */
    private class Reader(private val file: ByteArray) {
        private val kept = ByteArrayOutputStream(file.size)
        private val profile = sortedMapOf<Int, ByteArray>()
        private var frame: Frame? = null
        private var turn = PictureTurn.None
        private var at = 2

        /** The picture; null for a file that ends early or holds a kind of JPEG that PDF does not have. */
        fun read(): JpegFile? {
            kept.write(byteArrayOf(MARK, START))
            var kind = nextMarker()
            while (kind != null && kind != END && take(kind)) kind = nextMarker()
            if (kind != END) return null
            kept.write(byteArrayOf(MARK, END.toByte()))
            return frame?.let { JpegFile(kept.toByteArray(), it.width, it.height, ImageColors(it.components, profileOf(it)), turn) }
        }

        /** Goes past the segment [kind], which begins at [at]; false if the file cannot be used with it. */
        private fun take(kind: Int): Boolean {
            val start = at
            at += lengthAt(start) ?: return false
            when (kind) {
                in APPS -> takeOfApp(kind, start)
                COMMENT -> Unit
                in FRAMES -> {
                    frame = frameAt(kind, start)
                    keep(kind, start)
                }
                SCAN -> {
                    skipScan()
                    keep(kind, start)
                }
                else -> keep(kind, start)
            }
            // What is drawn needs to be told what it is first.
            return frame != null || kind != SCAN && kind !in FRAMES
        }

        /** Takes from a segment that programs keep their own data in what the picture is drawn with. */
        private fun takeOfApp(kind: Int, start: Int) = when {
            kind == APP_JFIF && startsWith(start, JFIF) -> kept.write(PLAIN_JFIF)
            kind == APP_EXIF && startsWith(start, EXIF) -> turn = ExifOrientation.read(file, start + LENGTH + EXIF.size, at) ?: turn
            kind == APP_PROFILE && startsWith(start, PROFILE) -> addProfile(start)
            kind == APP_ADOBE && startsWith(start, ADOBE) -> keep(kind, start)
            else -> Unit
        }

        /** The kind of the marker at [at], which is moved past it; null at the end or where there is none. */
        private fun nextMarker(): Int? {
            if (at >= file.size || file[at] != MARK) return null
            while (at < file.size && file[at] == MARK) at++
            if (at >= file.size) return null
            return file[at++].toInt() and BYTE
        }

        /** How long the segment at [start] is, with the length itself; null if it goes past the end. */
        private fun lengthAt(start: Int): Int? {
            if (start + LENGTH > file.size) return null
            return file.short(start).takeIf { it >= LENGTH && start + it <= file.size }
        }

        /** Moves [at] past what is drawn, up to the next marker that is not part of it. */
        private fun skipScan() {
            while (at + 1 < file.size && !isMarkerAt(at)) at++
        }

        /** Whether what is drawn ends at [place]: there a 0, a restart or another mark after a mark is part of it. */
        private fun isMarkerAt(place: Int): Boolean {
            val next = file[place + 1].toInt() and BYTE
            return file[place] == MARK && next != 0 && next !in NOT_THE_END
        }

        private fun keep(kind: Int, start: Int) {
            kept.write(byteArrayOf(MARK, kind.toByte()))
            kept.write(file, start, at - start)
        }

        private fun startsWith(start: Int, name: ByteArray): Boolean =
            start + LENGTH + name.size <= at && name.indices.all { file[start + LENGTH + it] == name[it] }

        private fun addProfile(start: Int) {
            val from = start + LENGTH + PROFILE.size + PROFILE_PART
            if (from < at) profile[file[from - PROFILE_PART].toInt() and BYTE] = file.copyOfRange(from, at)
        }

        private fun frameAt(kind: Int, start: Int): Frame? {
            if (kind !in FRAMES_OF_PDF || at - start < FRAME_BYTES || file[start + LENGTH].toInt() != BITS) return null
            val height = file.short(start + FRAME_HEIGHT)
            val width = file.short(start + FRAME_WIDTH)
            val components = file[start + FRAME_COMPONENTS].toInt()
            // Four are inks, which programs write in two ways: the system's decoder knows which.
            return Frame(width, height, components).takeIf { width > 0 && height > 0 && components in setOf(1, COLORS) }
        }

        /** The profile, if it is for colors as [frame] has them. */
        private fun profileOf(frame: Frame): ByteArray? {
            val whole = ByteArrayOutputStream().also { out -> profile.values.forEach(out::write) }.toByteArray()
            if (whole.size < PROFILE_HEADER || profile.lastKey() != profile.size) return null
            val space = String(whole, PROFILE_SPACE, PROFILE_SPACE_BYTES, Charsets.US_ASCII)
            return whole.takeIf { space == if (frame.components == 1) "GRAY" else "RGB " }
        }
    }

    private class Frame(val width: Int, val height: Int, val components: Int)

    companion object {
        private const val BYTE = 0xFF
        private const val MARK = 0xFF.toByte()
        private const val START = 0xD8.toByte()
        private const val END = 0xD9
        private const val SCAN = 0xDA
        private const val COMMENT = 0xFE
        private const val APP_JFIF = 0xE0
        private const val APP_EXIF = 0xE1
        private const val APP_PROFILE = 0xE2
        private const val APP_ADOBE = 0xEE
        private val APPS = 0xE0..0xEF
        private val NOT_THE_END = (0xD0..0xD7) + BYTE

        /** Every kind of picture, and those PDF has: drawn at once or in several passes, with Huffman's codes. */
        private val FRAMES = (0xC0..0xCF).toSet() - setOf(0xC4, 0xC8, 0xCC)
        private val FRAMES_OF_PDF = 0xC0..0xC2

        private const val LENGTH = 2
        private const val BITS = 8
        private const val COLORS = 3
        private const val FRAME_BYTES = 8
        private const val FRAME_HEIGHT = 3
        private const val FRAME_WIDTH = 5
        private const val FRAME_COMPONENTS = 7
        private const val PROFILE_PART = 2
        private const val PROFILE_HEADER = 128
        private const val PROFILE_SPACE = 16
        private const val PROFILE_SPACE_BYTES = 4

        private val JFIF = "JFIF\u0000".encodeToByteArray()
        private val EXIF = "Exif\u0000\u0000".encodeToByteArray()
        private val PROFILE = "ICC_PROFILE\u0000".encodeToByteArray()
        private val ADOBE = "Adobe".encodeToByteArray()

        /** Says that this is a JFIF file, whose colors are as usual, and holds no smaller picture. */
        private val PLAIN_JFIF = byteArrayOf(MARK, 0xE0.toByte(), 0, 16) + JFIF + byteArrayOf(1, 1, 0, 0, 1, 0, 1, 0, 0)

        /** Whether [bytes] are the start of a JPEG file. */
        fun isOne(bytes: ByteArray): Boolean = bytes.size > 2 && bytes[0] == MARK && bytes[1] == START

        /** [file] taken apart; null if it is no JPEG that a PDF can hold as it is. */
        fun read(file: ByteArray): JpegFile? = if (isOne(file)) Reader(file).read() else null
    }
}

/** Finds how a camera was held in the EXIF data of a picture (TIFF 6.0, section 2; EXIF 2.32, 4.6.4). */
internal object ExifOrientation {
    private const val HEADER = 8
    private const val ENTRY = 12
    private const val ORIENTATION = 0x0112
    private const val VALUE = 8

    /** Where the two halves of the place of the first entry are, for the lesser first; the other way round otherwise. */
    private const val FIRST_LOW = 4
    private const val FIRST_HIGH = 6
    private const val SHORT_BITS = 16
    private const val LITTLE = 0x4949
    private const val BIG = 0x4D4D

    /** The orientation in the bytes of [file] from [start] up to [end]; null if they do not say. */
    fun read(file: ByteArray, start: Int, end: Int): PictureTurn? {
        if (end - start < HEADER) return null
        val isLittle = when (file.short(start)) {
            LITTLE -> true
            BIG -> false
            else -> return null
        }

        fun short(at: Int) = if (isLittle) java.lang.Short.toUnsignedInt(file.short(at).toShort().reversed()) else file.short(at)
        val (high, low) = if (isLittle) FIRST_HIGH to FIRST_LOW else FIRST_LOW to FIRST_HIGH
        val first = short(start + high) shl SHORT_BITS or short(start + low)
        if (first < HEADER || first > end - start - 2) return null
        val entries = start + first
        val places = (0 until short(entries)).asSequence().map { entries + 2 + it * ENTRY }
        val place = places.takeWhile { it + ENTRY <= end }.firstOrNull { short(it) == ORIENTATION }
        return place?.let { PictureTurn.entries.getOrNull(short(it + VALUE) - 1) }
    }

    private fun Short.reversed(): Short = java.lang.Short.reverseBytes(this)
}

/** The two bytes at [at] as a number, the greater first. */
private fun ByteArray.short(at: Int): Int = java.lang.Short.toUnsignedInt(ByteBuffer.wrap(this, at, Short.SIZE_BYTES).short)
