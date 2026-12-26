// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import eu.gn33.papricot.core.engine.mupdf.DanglingReferences.Companion.forEachReference

/**
 * Runs [action] on every object of this document a reader can come to from its trailer, with its number and what it holds in
 * MuPDF's compact form, and [beyond] on the number of every one referred to that is past the end of the document's table.
 *
 * Only those are read, as only they lead a reader anywhere: the others are never loaded, so one of them with a broken
 * offset does not make MuPDF repair the file in the middle of an edit, nor stay in memory for the rest of the session. One that
 * cannot be read refers to nothing. Called under the document lock.
 */
internal inline fun PDFDocument.forEachReachable(beyond: (Int) -> Unit = {}, action: (number: Int, text: String) -> Unit) {
    val count = countObjects()
    val seen = BooleanArray(count)
    val pending = ArrayDeque<Int>()
    var text = trailer.using { it.toString(true, true) }
    while (true) {
        forEachReference(text.orEmpty()) { number ->
            if (number >= count) {
                beyond(number)
            } else if (number > 0 && !seen[number]) {
                seen[number] = true
                pending.addLast(number)
            }
        }
        val next = pending.removeFirstOrNull() ?: return
        text = textOf(next)
        action(next, text.orEmpty())
    }
}

/** Object [number] in MuPDF's compact form; null if MuPDF cannot read it, when it refers to nothing it reads either. */
internal fun PDFDocument.textOf(number: Int): String? = try {
    newIndirect(number, 0).using { reference -> reference.resolve().using { it.toString(true, true) } }
} catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
    null
}
