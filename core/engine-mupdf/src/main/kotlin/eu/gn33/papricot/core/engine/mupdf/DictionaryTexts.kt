// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFObject

// What dictionaries hold, as text, for keys the binding cannot look up.

/** This dictionary's keys as the file has them, "/Name" with "#xx" for each byte that is not plain; none if it is no dictionary. */
internal fun PDFObject.keyTexts(): List<String> {
    if (!isDictionary) return emptyList()
    return asSequence().map { key -> key.using { it.text() } }.toList()
}

/** Whether a key, as [keyTexts] gives it, may be looked up by its name: the binding ends the process on some that are not plain. */
internal fun isPlain(keyText: String): Boolean = '#' !in keyText

/**
 * What this dictionary has for each of its keys, both as [text]: for keys that are not plain, whose bytes need not be the text
 * of any name, so the binding can look up none of them.
 */
internal fun PDFObject.entryTexts(): Map<String, String> = if (isDictionary) entriesIn(contentText()) else emptyMap()

/** The entries of the dictionary [text] is, as MuPDF writes it. */
internal fun entriesIn(text: String): Map<String, String> = buildMap {
    var key: String? = null
    var start = 0
    var depth = 0
    for (token in ENTRY_TOKEN.findAll(text, "<<".length)) {
        val end = token.range.last + 1
        if (key == null) {
            // The end of the dictionary, if it is no key.
            if (!token.value.startsWith("/")) break
            key = token.value
            start = end
        } else {
            if (token.value == "<<" || token.value == "[") depth++
            if (token.value == ">>" || token.value == "]") depth--
            if (depth == 0) {
                put(key, text.substring(start, end).trim())
                key = null
            }
        }
    }
}

/** A string, the start or end of a dictionary or array, a name, a reference, or anything else, whichever comes first. */
private val ENTRY_TOKEN = Regex("""\((?:[^\\()]++|\\.)*+\)|<<|>>|<[^<>]*+>|[\[\]]|/[^\s/\[\]<>()]*+|\d+ \d+ R|[^\s/\[\]<>()]++""")
