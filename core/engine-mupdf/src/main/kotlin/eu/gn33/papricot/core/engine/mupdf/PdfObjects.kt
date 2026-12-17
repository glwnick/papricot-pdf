// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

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
