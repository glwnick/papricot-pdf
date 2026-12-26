// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import eu.gn33.papricot.core.engine.mupdf.DanglingReferences.Companion.forEachReference
import java.security.MessageDigest

/**
 * Leads everything in a document that refers to one of several equal pictures, fonts or color profiles to the first of them, so
 * the others are left out when it is written. Only these are brought together: two pages, fields or layers that happen to
 * be equal are still two, and an app may change the look of one annotation and not mean another's.
 */
internal class SameStreams(private val document: PDFDocument, private val step: () -> Unit) {
    /** Returns whether there were any. */
    fun bringTogether(): Boolean {
        var found = false
        // Pictures with equal masks are equal only once the masks are one.
        repeat(ROUNDS) {
            val firsts = firstOfEach()
            if (firsts.isEmpty()) return found
            replace(firsts)
            found = true
        }
        return found
    }

    /** The number of the first equal stream, for each that has one before it. */
    private fun firstOfEach(): Map<Int, Int> {
        val alike = LinkedHashMap<String, MutableList<Int>>()
        document.forEachReachable { number, text ->
            // The length is in the text, so few streams that differ are ever compared.
            if (KINDS.any(text::contains) && isStream(number)) alike.getOrPut(text) { mutableListOf() }.add(number)
        }
        val firsts = HashMap<Int, Int>()
        for (numbers in alike.values) {
            if (numbers.size < 2) continue
            val seen = HashMap<String, Int>()
            for (number in numbers.sorted()) {
                step()
                val first = seen.getOrPut(digestOf(number) ?: continue) { number }
                if (first != number) firsts[number] = first
            }
        }
        return firsts
    }

    private fun isStream(number: Int): Boolean = document.newIndirect(number, 0).using { it.isStream }

    private fun digestOf(number: Int): String? = document.newIndirect(number, 0).using { stream ->
        if (stream.get("Length").using { it.asInteger() } > MAX_COMPARED_BYTES) return null
        MessageDigest.getInstance("SHA-256").digest(stream.readRawStream()).joinToString("") { "%02x".format(it) }
    }

    private fun replace(firsts: Map<Int, Int>) {
        val referring = mutableListOf<Int>()
        document.forEachReachable { number, text ->
            var refers = false
            forEachReference(text) { if (it in firsts) refers = true }
            if (refers) referring += number
        }
        for (number in referring) {
            step()
            document.newIndirect(number, 0).using { replaceIn(it, firsts) }
        }
    }

    /** Works on [container] and what is directly in it. */
    private fun replaceIn(container: PDFObject, firsts: Map<Int, Int>) {
        if (container.isArray) {
            for (index in 0 until container.size()) {
                container.get(index).using { value ->
                    val first = firstOf(value, firsts)
                    if (first == null) replaceIfDirect(value, firsts) else reference(first) { container.put(index, it) }
                }
            }
            return
        }
        val changed = mutableListOf<Pair<Int, Int>>()
        var place = 0
        container.forEachEntry { _, value ->
            val first = firstOf(value, firsts)
            if (first == null) replaceIfDirect(value, firsts) else changed += place to first
            place++
        }
        for ((at, first) in changed) {
            // Putting a value in place of another moves no entry.
            keyAt(container, at).using { key -> reference(first) { container.put(key, it) } }
        }
    }

    private fun keyAt(dictionary: PDFObject, place: Int): PDFObject {
        for ((index, key) in dictionary.withIndex()) if (index == place) return key else key.destroy()
        error("No entry $place")
    }

    private fun replaceIfDirect(value: PDFObject, firsts: Map<Int, Int>) {
        if (!value.isIndirect && (value.isArray || value.isDictionary)) replaceIn(value, firsts)
    }

    private fun firstOf(value: PDFObject, firsts: Map<Int, Int>): Int? = if (value.isIndirect) firsts[value.asIndirect()] else null

    private inline fun reference(number: Int, use: (PDFObject) -> Unit) = document.newIndirect(number, 0).using(use)

    private companion object {
        const val ROUNDS = 3

        /** A picture larger than this is not read as a whole only to compare it. */
        const val MAX_COMPARED_BYTES = 32 shl 20

        /** Pictures, font files and color profiles, in MuPDF's compact form. */
        val KINDS =
            listOf("/Subtype/Image", "/Length1 ", "/Subtype/CIDFontType0C", "/Subtype/Type1C", "/Subtype/OpenType", "/N 1", "/N 3", "/N 4")
    }
}
