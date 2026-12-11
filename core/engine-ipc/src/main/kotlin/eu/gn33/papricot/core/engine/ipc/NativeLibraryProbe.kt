// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Tells whether a native library is mapped into the calling process, from `/proc/self/maps`.
 *
 * Libraries loaded straight from the APK (the default) appear in the maps only as `base.apk` at some file offset, so
 * the probe finds where the library is stored inside the APK and looks for mappings in that byte range.
 * Extracted libraries appear under their own file name.
 */
internal object NativeLibraryProbe {
    fun isLoaded(libraryFileName: String, apkPaths: List<String>): Boolean {
        val maps = File("/proc/self/maps").readLines().map { it.split(WHITESPACE, limit = MAPS_FIELDS) }
        if (maps.any { it.size == MAPS_FIELDS && it.last().endsWith("/$libraryFileName") }) return true
        return apkPaths.any { apk ->
            val stored = storedRanges(apk) { it.startsWith("lib/") && it.endsWith("/$libraryFileName") }
            maps.any { fields ->
                fields.size == MAPS_FIELDS && fields.last() == apk && stored.any { fields[OFFSET_FIELD].toLong(HEX) in it }
            }
        }
    }

    /** Byte ranges, within the zip file at [path], of the data of every entry whose name matches [select]. */
    private fun storedRanges(path: String, select: (String) -> Boolean): List<LongRange> = RandomAccessFile(path, "r").use { zip ->
        val end = findEndOfCentralDirectory(zip)
        val entries = zip.u16(end + EOCD_ENTRY_COUNT)
        var header = zip.u32(end + EOCD_DIRECTORY_OFFSET)
        val ranges = mutableListOf<LongRange>()
        repeat(entries) {
            check(zip.u32(header) == CENTRAL_HEADER_SIGNATURE) { "Broken central directory in $path" }
            val size = zip.u32(header + CENTRAL_COMPRESSED_SIZE)
            val nameLength = zip.u16(header + CENTRAL_NAME_LENGTH)
            val extraLength = zip.u16(header + CENTRAL_EXTRA_LENGTH)
            val commentLength = zip.u16(header + CENTRAL_COMMENT_LENGTH)
            val localHeader = zip.u32(header + CENTRAL_LOCAL_OFFSET)
            val name = ByteArray(nameLength).also {
                zip.seek(header + CENTRAL_HEADER_BYTES)
                zip.readFully(it)
            }.decodeToString()
            if (select(name)) {
                val localExtras = zip.u16(localHeader + LOCAL_NAME_LENGTH) + zip.u16(localHeader + LOCAL_EXTRA_LENGTH)
                val data = localHeader + LOCAL_HEADER_BYTES + localExtras
                ranges += data until data + size
            }
            header += CENTRAL_HEADER_BYTES + nameLength + extraLength + commentLength
        }
        ranges
    }

    private fun findEndOfCentralDirectory(zip: RandomAccessFile): Long {
        val earliest = maxOf(0L, zip.length() - EOCD_BYTES - MAX_COMMENT_BYTES)
        var position = zip.length() - EOCD_BYTES
        while (position >= earliest) {
            if (zip.u32(position) == EOCD_SIGNATURE) return position
            position--
        }
        error("Not a zip file")
    }

    /** Zip fields are little-endian and unsigned. */
    private fun RandomAccessFile.littleEndian(position: Long, size: Int): ByteBuffer {
        seek(position)
        return ByteBuffer.wrap(ByteArray(size).also(::readFully)).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun RandomAccessFile.u16(position: Long): Int = littleEndian(position, Short.SIZE_BYTES).short.toUShort().toInt()

    private fun RandomAccessFile.u32(position: Long): Long = littleEndian(position, Int.SIZE_BYTES).int.toUInt().toLong()

    private val WHITESPACE = Regex("\\s+")
    private const val MAPS_FIELDS = 6
    private const val OFFSET_FIELD = 2
    private const val HEX = 16

    private const val EOCD_SIGNATURE = 0x06054b50L
    private const val EOCD_BYTES = 22L
    private const val MAX_COMMENT_BYTES = 0xFFFFL
    private const val EOCD_ENTRY_COUNT = 10L
    private const val EOCD_DIRECTORY_OFFSET = 16L

    private const val CENTRAL_HEADER_SIGNATURE = 0x02014b50L
    private const val CENTRAL_HEADER_BYTES = 46L
    private const val CENTRAL_COMPRESSED_SIZE = 20L
    private const val CENTRAL_NAME_LENGTH = 28L
    private const val CENTRAL_EXTRA_LENGTH = 30L
    private const val CENTRAL_COMMENT_LENGTH = 32L
    private const val CENTRAL_LOCAL_OFFSET = 42L

    private const val LOCAL_HEADER_BYTES = 30L
    private const val LOCAL_NAME_LENGTH = 26L
    private const val LOCAL_EXTRA_LENGTH = 28L
}
