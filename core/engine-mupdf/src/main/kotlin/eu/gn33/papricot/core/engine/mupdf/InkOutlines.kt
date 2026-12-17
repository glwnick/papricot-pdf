// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.model.Point
import kotlin.math.abs
import com.artifex.mupdf.fitz.Point as FitzPoint
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * The outline of ink as [InkAppearance] wrote it, read back from its appearance stream (docs/adr/0044-selecting-and-erasing.md),
 * so ink that is moved, resized, recolored or partly erased keeps the shape a stylus gave it.
 *
 * Only a stream exactly as [InkAppearance] writes it is read: placed as written (an identity `/Matrix`, or none, its
 * `/BBox` the annotation's `/Rect`), with nothing but its opacity, its color and filled shapes. Any other is another app's, or
 * MuPDF's, which MuPDF draws again from the ink's lines. Called under the document lock.
 */
internal object InkOutlines {
    /** How far a box may differ from another and still be the same, in points: what writing three decimals rounds. */
    private const val SAME = 0.01f
    private val IDENTITY = listOf(1f, 0f, 0f, 1f, 0f, 0f)

    /** [annotation]'s outline in page coordinates (moved by [origin], the bounds of [page]); null if it has none of ours. */
    fun read(page: PDFPage, origin: FitzRect, annotation: PDFAnnotation): List<List<Point>>? {
        val toPage = page.transform
        val shapes = annotation.getObject().using { dictionary ->
            dictionary.get("AP").using { appearances ->
                appearances.get("N").using { stream ->
                    if (!stream.isStream || !placedAsWritten(dictionary, stream)) return null
                    parse(String(stream.readStream(), Charsets.ISO_8859_1))
                }
            }
        } ?: return null
        return shapes.map { shape -> shape.map { (x, y) -> FitzPoint(x, y).transform(toPage).toModel(origin) } }
    }

    /** Whether [stream] is drawn where it was written: with an identity matrix or none, its box the annotation's rectangle. */
    private fun placedAsWritten(dictionary: PDFObject, stream: PDFObject): Boolean {
        val identity = stream.get("Matrix").using { matrix -> matrix.isNull || matrix.numbers(IDENTITY.size) == IDENTITY }
        val box = stream.get("BBox").using { it.numbers(RECT_NUMBERS) }
        val rect = dictionary.get("Rect").using { it.numbers(RECT_NUMBERS) }
        return identity && box != null && rect != null && box.zip(rect).all { (a, b) -> abs(a - b) <= SAME }
    }

    /**
     * The shapes [stream] fills, each a list of x and y in the PDF's coordinates; null if it is not one [InkAppearance]
     * writes: `/H gs` at most, then a color by `rg`, then shapes of `m`, `l` and `h`, filled once by `f`.
     */
    fun parse(stream: String): List<List<Pair<Float, Float>>>? {
        val reader = InkOutlineReader()
        for (token in stream.split(' ', '\n', '\r', '\t')) {
            if (token.isNotEmpty() && !reader.read(token)) return null
        }
        return reader.shapes.takeIf { reader.filled && it.isNotEmpty() }
    }
}

/** Reads an outline's stream token by token, as [InkOutlines.parse] says. */
private class InkOutlineReader {
    val shapes = mutableListOf<List<Pair<Float, Float>>>()
    var filled = false
        private set
    private var shape = mutableListOf<Pair<Float, Float>>()
    private val numbers = mutableListOf<Float>()
    private var colored = false

    /** Takes [token]; false if the stream is not one of ours. */
    fun read(token: String): Boolean {
        if (filled) return false
        val number = token.toFloatOrNull()?.takeUnless { token.contains('e', ignoreCase = true) }
        if (number != null) {
            numbers += number
            return true
        }
        val ok = operator(token)
        numbers.clear()
        return ok
    }

    private fun operator(token: String): Boolean = when (token) {
        "/H", "gs" -> numbers.isEmpty() && !colored
        "rg" -> (numbers.size == COLOR_NUMBERS && !colored).also { colored = true }
        "m" -> addPoint(first = true)
        "l" -> addPoint(first = false)
        "h" -> closeShape()
        "f" -> (colored && numbers.isEmpty() && shape.isEmpty()).also { filled = true }
        else -> false
    }

    /** Adds the point given to the shape: its [first], which starts it, or another. */
    private fun addPoint(first: Boolean): Boolean {
        if (!colored || numbers.size != 2 || first != shape.isEmpty()) return false
        shape += numbers[0] to numbers[1]
        return true
    }

    private fun closeShape(): Boolean {
        if (!colored || numbers.isNotEmpty() || shape.isEmpty()) return false
        shapes += shape
        shape = mutableListOf()
        return true
    }

    private companion object {
        const val COLOR_NUMBERS = 3
    }
}
