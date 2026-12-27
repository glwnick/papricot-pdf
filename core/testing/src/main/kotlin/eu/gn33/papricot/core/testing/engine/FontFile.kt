// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import java.nio.ByteBuffer

/** A TrueType or OpenType file taken apart into its [tables], so tests can change one and put it together again. */
class FontFile(private val version: Int, private val tables: Map<String, ByteArray>) {
    val names: Set<String> get() = tables.keys

    fun table(name: String): ByteArray = checkNotNull(tables[name]) { "No table $name in $names" }

    fun with(name: String, table: ByteArray): FontFile = FontFile(version, tables + (name to table))

    /** This font with [value] for the two bytes at [offset] of table [name]. */
    fun withNumber(name: String, offset: Int, value: Int): FontFile =
        with(name, table(name).copyOf().also { ByteBuffer.wrap(it).putShort(offset, value.toShort()) })

    fun bytes(): ByteArray = directoryAt(0)

    /** The file of this font as it is [start] bytes into a larger one. */
    private fun directoryAt(start: Int): ByteArray {
        val header = HEADER_BYTES + tables.size * ENTRY_BYTES
        val file = ByteBuffer.allocate(header + tables.values.sumOf { padded(it.size) })
        file.putInt(version).putShort(tables.size.toShort()).putShort(0).putShort(0).putShort(0)
        var at = header
        for ((name, table) in tables.toSortedMap()) {
            file.put(name.encodeToByteArray()).putInt(0).putInt(start + at).putInt(table.size)
            table.copyInto(file.array(), at)
            at += padded(table.size)
        }
        return file.array()
    }

    companion object {
        private const val HEADER_BYTES = 12
        private const val ENTRY_BYTES = 16
        private const val NAME_BYTES = 4
        private const val COLLECTION = "ttcf"
        private const val COLLECTION_VERSION = 0x10000

        private fun padded(size: Int): Int = (size + Int.SIZE_BYTES - 1) / Int.SIZE_BYTES * Int.SIZE_BYTES

        fun of(bytes: ByteArray): FontFile {
            val file = ByteBuffer.wrap(bytes)
            val version = file.getInt()
            val count = file.getShort().toInt()
            val tables = (0 until count).associate { index ->
                val entry = HEADER_BYTES + index * ENTRY_BYTES
                val offset = file.getInt(entry + 2 * NAME_BYTES)
                val end = offset + file.getInt(entry + 3 * NAME_BYTES)
                String(bytes, entry, NAME_BYTES, Charsets.US_ASCII) to bytes.copyOfRange(offset, end)
            }
            return FontFile(version, tables)
        }

        /** One file with all [fonts], as a `.ttc` is. */
        fun collectionOf(fonts: List<FontFile>): ByteArray {
            val header = HEADER_BYTES + fonts.size * Int.SIZE_BYTES
            val starts = mutableListOf<Int>()
            var parts = ByteArray(0)
            for (font in fonts) {
                val start = header + parts.size
                starts += start
                parts += font.directoryAt(start)
            }
            val file = ByteBuffer.allocate(header)
            file.put(COLLECTION.encodeToByteArray()).putInt(COLLECTION_VERSION).putInt(fonts.size)
            starts.forEach { file.putInt(it) }
            return file.array() + parts
        }
    }
}
