// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import java.nio.ByteBuffer

/** Writes small documents that tests make up themselves, such as ones too large to keep as files. */
object TestPdf {
    /**
     * A document of [objects], numbered from 1, the first of which is its catalog, and that with number [information], if there is
     * one, its information dictionary.
     */
    fun of(objects: List<String>, information: Int? = null): ByteArray {
        val pieces = mutableListOf("%PDF-1.7\n")
        var size = pieces.single().length
        fun write(text: String) {
            pieces += text
            size += text.length
        }
        val offsets = objects.mapIndexed { index, content ->
            size.also { listOf("${index + 1} 0 obj\n", content, "\nendobj\n").forEach(::write) }
        }
        val xref = size
        write("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { write("${it.toString().padStart(OFFSET_DIGITS, '0')} 00000 n \n") }
        val info = if (information == null) "" else " /Info $information 0 R"
        write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R$info >>\nstartxref\n$xref\n%%EOF\n")
        // Only once in memory, of which some documents take a good part of what a test has.
        val document = ByteBuffer.allocate(size)
        for (piece in pieces) document.put(piece.toByteArray(Charsets.ISO_8859_1))
        return document.array()
    }

    /**
     * A page with [lines] in Helvetica below each other, close enough to be one paragraph. [toUnicode] says which letters
     * the characters of the lines stand for, if not for themselves.
     */
    fun ofLines(lines: List<String>, toUnicode: Map<Char, Char> = emptyMap()): ByteArray {
        val height = LEADING * (lines.size + 2)
        val content = lines.withIndex().joinToString("\n") { (index, line) ->
            "BT /F1 $SIZE Tf $SIZE ${height - LEADING * (index + 2)} Td ($line) Tj ET"
        }
        val letters = toUnicode.entries.joinToString("\n") { (code, letter) -> "<%02x> <%04x>".format(code.code, letter.code) }
        val map = "/CMapName /Test def\n1 begincodespacerange\n<00> <ff>\nendcodespacerange\n" +
            "${toUnicode.size} beginbfchar\n$letters\nendbfchar"
        return of(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $WIDTH $height] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica" + (if (toUnicode.isEmpty()) "" else " /ToUnicode 6 0 R") + " >>",
                stream(content),
                stream(map),
            ),
        )
    }

    private fun stream(content: String) = "<< /Length ${content.length} >>\nstream\n$content\nendstream"

    private const val OFFSET_DIGITS = 10
    private const val SIZE = 10
    private const val LEADING = 12
    private const val WIDTH = 600
}
