// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

/**
 * A PDF file of [objects], numbered from 1 with object 1 its catalog, and a correct cross-reference table, but for object
 * [misplaced], which the table lists where object 2 is.
 */
internal fun pdfOf(objects: List<String>, misplaced: Int = 0): ByteArray {
    val pdf = StringBuilder("%PDF-1.7\n")
    val offsets = objects.mapIndexed { index, body ->
        pdf.length.also { pdf.append("${index + 1} 0 obj\n$body\nendobj\n") }
    }
    val table = pdf.length
    pdf.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
    for ((index, offset) in offsets.withIndex()) pdf.append(
        "%010d 00000 n \n".format(if (index + 1 == misplaced) offsets[1] else offset)
    )
    pdf.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n")
    return pdf.toString().encodeToByteArray()
}
