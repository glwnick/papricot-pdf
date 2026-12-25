// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFObject

// PDF objects as text, which is how VersionComparison tells whether they are alike.

/** What an object there is none of holds. */
internal const val NO_OBJECT = "null"

/** This value as the file has it, with what it refers to as "12 0 R". The binding gives no text at all for an object there is none of. */
internal fun PDFObject.text(): String = if (isNull) NO_OBJECT else toString(true, true) ?: NO_OBJECT

/** What the object this refers to holds, or, for a value written in place, that value, as [text]. */
internal fun PDFObject.contentText(): String = if (isIndirect) resolve().using { it.text() } else text()

/** What this array holds, each as [text]; nothing if there is none, null if it is anything else. */
internal fun PDFObject.itemTexts(): List<String>? = when {
    isNull -> emptyList()
    isArray -> (0 until size()).map { index -> get(index).using { it.text() } }
    else -> null
}

internal fun PDFObject.isNamed(name: String): Boolean = FormValues.nameOf(this) == name

/** Runs [block] on what this dictionary and [other] have for [key]. */
internal inline fun PDFObject.pairs(other: PDFObject, key: String, block: (PDFObject, PDFObject) -> Unit) =
    get(key).using { mine -> other.get(key).using { block(mine, it) } }

/** Whether two streams hold the same bytes, as they are in the file. */
internal fun sameStreams(first: PDFObject, second: PDFObject): Boolean {
    val old = first.readRawStreamBuffer()
    try {
        val new = second.readRawStreamBuffer()
        try {
            return sameBytes(old, new)
        } finally {
            new.destroy()
        }
    } finally {
        old.destroy()
    }
}

private fun sameBytes(first: Buffer, second: Buffer): Boolean {
    val size = first.length
    if (size != second.length) return false
    val a = ByteArray(minOf(size, CHUNK_BYTES))
    val b = ByteArray(a.size)
    return (0 until size step CHUNK_BYTES).all { start ->
        val count = minOf(CHUNK_BYTES, size - start)
        val _ = first.readBytesInto(start, a, 0, count)
        val _ = second.readBytesInto(start, b, 0, count)
        a.contentEquals(b)
    }
}

/** The number of the object [text] refers to, if that is all it is. */
internal fun numberIn(text: String): Int? = REFERENCE.matchEntire(text)?.groupValues?.get(1)?.toIntOrNull()

/**
 * The numbers of the objects [text], a PDF value as MuPDF writes it, refers to as "12 0 R", but not what looks like
 * that inside its strings and names.
 */
internal fun referencesIn(text: String): List<Int> {
    if ('R' !in text) return emptyList()
    return TOKEN.findAll(text).mapNotNull { it.groups[1]?.value?.toIntOrNull() }.toList()
}

private val REFERENCE = Regex("(\\d+) \\d+ R")

/** A string, a name, a reference, or a number, whichever comes first. */
private val TOKEN = Regex("""\((?:[^\\()]++|\\.)*+\)|/[^\s/\[\]<>()]*+|(\d+) \d+ R|[\d.+-]++""")

private const val CHUNK_BYTES = 256 * 1024
