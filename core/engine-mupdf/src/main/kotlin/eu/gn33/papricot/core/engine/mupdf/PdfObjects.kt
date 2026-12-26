// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Point as FitzPoint
import com.artifex.mupdf.fitz.Rect as FitzRect

/** Runs [block] with this object, which is let go afterwards. Called under the document lock. */
internal inline fun <T> PDFObject.using(block: (PDFObject) -> T): T {
    try {
        return block(this)
    } finally {
        destroy()
    }
}

/**
 * Adds [value] to the document as an object of its own and gives a reference to it, which the caller lets go; [value]
 * stays the caller's. Never call the binding's `addObject`: it drops the caller's reference to the object and gives it
 * back in place of the reference, so letting both go frees an object the document still holds.
 */
internal fun PDFDocument.addOwnObject(value: PDFObject): PDFObject = createObject().also { reference ->
    try {
        reference.writeObject(value)
    } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
        reference.destroy()
        throw e
    }
}

/**
 * Adds [item] at the end of this array, which keeps a reference of its own; [item] stays the caller's. Never call the
 * binding's `push` with an object: it drops the caller's reference to it, so letting it go later frees it too soon.
 */
internal fun PDFObject.append(item: PDFObject) = put(size(), item)

/**
 * Deletes [key] from this dictionary if it is there. MuPDF's own `delete` counts as a change either way: it drops the
 * drawings it made of the fields without one, which it then makes again for every page it has loaded (docs/adr/0056-form-performance.md).
 */
internal fun PDFObject.forget(key: String) {
    if (!get(key).using { it.isNull }) delete(key)
}

/**
 * Runs [make] on each of these, in order, as nested operations of the journal's, halved again and again. MuPDF compares every
 * object an operation changed with every other each time one nested in it ends, as one does for each appearance it writes:
 * nested directly in a step that changes thousands of objects, they would take minutes.
 */
internal fun <T, R> List<T>.inNestedOperations(document: PDFDocument, make: (T) -> R): List<R> {
    if (size <= 1) return map(make)
    return listOf(subList(0, size / 2), subList(size / 2, size)).flatMap { half ->
        document.beginOperation("Part")
        var made = false
        try {
            half.inNestedOperations(document, make).also { made = true }
        } finally {
            if (made) document.endOperation() else document.abandonOperation()
        }
    }
}

/**
 * What this dictionary has for its key at [place], for the caller to let go. The binding's `get` ends the process on a key
 * that is no UTF-8, so what a key from a file is for is found this way (`dictionary_entries.c`).
 */
internal fun PDFObject.valueAt(place: Int): PDFObject = get("$ENTRY_PLACE$place")

/**
 * Runs [block] with every key of this dictionary and what it has for it, both let go afterwards; not at all if it is none.
 * [block] must not change this dictionary.
 */
internal inline fun PDFObject.forEachEntry(block: (key: PDFObject, value: PDFObject) -> Unit) {
    if (!isDictionary) return
    for ((place, key) in this.withIndex()) key.using { valueAt(place).using { value -> block(key, value) } }
}

/** What `dictionary_entries.c` takes for the place of an entry rather than its key. */
private const val ENTRY_PLACE = '\u0001'

/** The numbers of this array, [count] of them if given; null if it is not such an array, or holds anything else. */
internal fun PDFObject.numbers(count: Int? = null): List<Float>? {
    if (!isArray || (count != null && size() != count)) return null
    val values = (0 until size()).map { index -> get(index).using { if (it.isNumber) it.asFloat() else Float.NaN } }
    return values.takeIf { list -> list.all { it.isFinite() } }
}

/** [numbers] as points, x then y. */
internal fun pointsOf(numbers: List<Float>): List<FitzPoint> = numbers.chunked(2) { (x, y) -> FitzPoint(x, y) }

/** The smallest rectangle around [points]. */
internal fun boundsOf(points: List<FitzPoint>): FitzRect =
    FitzRect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })

/** How many numbers a rectangle is written as. */
internal const val RECT_NUMBERS = 4
