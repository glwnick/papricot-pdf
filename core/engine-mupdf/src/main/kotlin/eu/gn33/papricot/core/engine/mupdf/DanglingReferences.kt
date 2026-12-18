// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument

/**
 * Keeps references to objects a document does not have from pointing at objects an edit adds (docs/adr/0047).
 *
 * A reference to an object the file does not hold means nothing (PDF 2.0, 7.3.10), and some files have them: one of the
 * corpus has a link whose appearance is `8 0 R` while its objects end at 6. MuPDF numbers every new object at the end of
 * the cross-reference table, so the square's appearance an edit added became object 8, and that link was drawn with it
 * once saved. Before an operation adds anything, [reserve] fills the table up to the highest such number with free
 * entries, which keep meaning nothing in the saved file and in every reader.
 *
 * Used under the document lock only.
 */
internal class DanglingReferences(private val document: PDFDocument) {
    /** The first number a new object may take; read from the document once, before its first edit. */
    private val firstFree: Int by lazy(LazyThreadSafetyMode.NONE) { firstFreeNumber() }

    /** Called inside an operation, before it adds objects: they are numbered past every dangling reference. */
    fun reserve() {
        while (document.countObjects() < firstFree) document.createObject().destroy()
    }

    /**
     * One more than the highest number of an object the document refers to beyond its table, within [MAX_RESERVED] of
     * its end: a reference further out is never reached, as an editing session adds far fewer objects.
     *
     * Only objects reachable from the trailer are read, as only they lead a reader to an object: the others are never
     * loaded, so one of them with a broken offset does not make MuPDF repair the file in the middle of an edit, nor stay
     * in memory for the rest of the session.
     */
    private fun firstFreeNumber(): Int {
        val count = document.countObjects()
        val limit = count + MAX_RESERVED
        var highest = count - 1
        val seen = BooleanArray(count)
        val pending = ArrayDeque<Int>()
        val follow = { text: String? ->
            if (text != null) {
                forEachReference(text) { number ->
                    if (number >= count) {
                        if (number in (highest + 1)..limit) highest = number
                    } else if (number > 0 && !seen[number]) {
                        seen[number] = true
                        pending.addLast(number)
                    }
                }
            }
        }
        follow(document.trailer.using { it.toString(true, true) })
        while (pending.isNotEmpty()) follow(textOf(pending.removeFirst()))
        return highest + 1
    }

    /** Object [number] in MuPDF's compact form; null if MuPDF cannot read it, when it refers to nothing it reads either. */
    private fun textOf(number: Int): String? = try {
        document.newIndirect(number, 0).using { reference -> reference.resolve().using { it.toString(true, true) } }
    } catch (@Suppress("TooGenericExceptionCaught") expected: RuntimeException) {
        null
    }

    internal companion object {

        /** How far past the table's end references are reserved: more objects than an editing session adds. */
        const val MAX_RESERVED = 10_000

        /**
         * Calls [action] with the number of every object [text], an object in MuPDF's compact form, refers to. That form
         * writes every reference as "12 0 R"; a string that only reads like one costs a free entry or a read. A plain scan,
         * as a regular expression takes twice as long as MuPDF takes to load the objects.
         */
        inline fun forEachReference(text: String, action: (Int) -> Unit) {
            var at = text.indexOf(" R")
            while (at >= 0) {
                val number = numberOfReferenceEndingAt(text, at)
                if (number >= 0) action(number)
                at = text.indexOf(" R", at + 2)
            }
        }

        /** The object number of the reference whose " R" starts at [at] in [text]; -1 if none ends there. */
        fun numberOfReferenceEndingAt(text: String, at: Int): Int {
            // Generation digits, a space, then the number's digits.
            var start = at
            while (start > 0 && text[start - 1].isAsciiDigit()) start--
            if (start == at || start < 2 || text[start - 1] != ' ') return -1
            val end = start - 1
            start = end
            while (start > 0 && text[start - 1].isAsciiDigit()) start--
            val isReference = start < end && end - start <= MAX_DIGITS && (start == 0 || !text[start - 1].isNumberPart())
            return if (isReference) text.substring(start, end).toInt() else -1
        }

        /** Object numbers stop at 8,388,607 (MuPDF's `PDF_MAX_OBJECT_NUMBER`), seven digits. */
        private const val MAX_DIGITS = 7

        private fun Char.isAsciiDigit() = this in '0'..'9'

        private fun Char.isNumberPart() = isAsciiDigit() || this == '.' || this == '-' || this == '+'
    }
}
