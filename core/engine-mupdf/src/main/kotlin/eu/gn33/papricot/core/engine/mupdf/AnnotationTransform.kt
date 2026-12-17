// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Where MuPDF draws an annotation's appearance on its page: `pdf_annot_transform` and `pdf_annot_display_rect` of
 * `pdf-annot.c`, ported for [Flattening]. The matrix is applied to the appearance as the `cm` before its `Do`.
 */
internal object AnnotationTransform {
    private const val QUARTER = 90
    private const val HALF = 180
    private const val THREE_QUARTERS = 270
    private const val WHOLE = 360f

    /** `FLT_EPSILON`, which `fz_rotate` compares angles with. */
    private val EPSILON = Math.ulp(1f)

    /**
     * The matrix that puts an appearance of [bbox] and [formMatrix] into an annotation of [rect], whose [flags] are as
     * `pdf_annot_flags` reports them (notes always no-zoom and no-rotate), on a page turned by [pageRotation] degrees.
     */
    fun of(rect: PdfBox, bbox: PdfBox, formMatrix: PdfMatrix, flags: Int, pageRotation: Int): PdfMatrix {
        val rotate = if (flags and PDFAnnotation.IS_NO_ROTATE != 0) pageRotation else 0
        val shown = displayRect(rect, bbox, flags, rotate)
        val box = formMatrix.map(bbox)
        val w = box.width
        val h = box.height
        val rotation = when (rotate) {
            QUARTER -> PdfMatrix(0f, h / w, -(w / h), 0f, w, 0f)
            HALF -> PdfMatrix(-1f, 0f, 0f, -1f, w, h)
            THREE_QUARTERS -> PdfMatrix(0f, -(h / w), w / h, 0f, 0f, h)
            else -> PdfMatrix.IDENTITY
        }
        val sx = if (w == 0f) 0f else shown.width / w
        val sy = if (h == 0f) 0f else shown.height / h
        return rotation then PdfMatrix(sx, 0f, 0f, sy, shown.x0 - box.x0 * sx, shown.y0 - box.y0 * sy)
    }

    /** `pdf_annot_display_rect`: a no-zoom annotation is its appearance's size at its top left, turned with the page. */
    private fun displayRect(rect: PdfBox, bbox: PdfBox, flags: Int, rotate: Int): PdfBox {
        var shown = rect
        if (flags and PDFAnnotation.IS_NO_ZOOM != 0) shown = PdfBox(rect.x0, rect.y1 - bbox.height, rect.x0 + bbox.width, rect.y1)
        if (rotate != 0) {
            val (px, py) = shown.x0 to shown.y1
            shown = (PdfMatrix.translate(-px, -py) then rotation(rotate) then PdfMatrix.translate(px, py)).map(shown)
        }
        return shown
    }

    /** `fz_rotate`, with its exact values for quarter turns. */
    private fun rotation(degrees: Int): PdfMatrix {
        var theta = degrees.toFloat()
        while (theta < 0) theta += WHOLE
        while (theta >= WHOLE) theta -= WHOLE
        val (s, c) = when {
            abs(theta) < EPSILON -> 0f to 1f
            abs(theta - QUARTER) < EPSILON -> 1f to 0f
            abs(theta - HALF) < EPSILON -> 0f to -1f
            abs(theta - THREE_QUARTERS) < EPSILON -> -1f to 0f
            else -> Math.toRadians(theta.toDouble()).let { sin(it).toFloat() to cos(it).toFloat() }
        }
        return PdfMatrix(c, s, -s, c, 0f, 0f)
    }
}

/** A PDF matrix, `a b c d e f` as PDF writes them. */
internal data class PdfMatrix(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    /** The numbers as PDF writes them. */
    val values: List<Float> get() = listOf(a, b, c, d, e, f)

    /** `fz_concat`: this, then [next]. */
    infix fun then(next: PdfMatrix): PdfMatrix = PdfMatrix(
        a * next.a + b * next.c,
        a * next.b + b * next.d,
        c * next.a + d * next.c,
        c * next.b + d * next.d,
        e * next.a + f * next.c + next.e,
        e * next.b + f * next.d + next.f,
    )

    /** `fz_transform_rect`: the box around [box]'s corners through this matrix. */
    fun map(box: PdfBox): PdfBox {
        val corners = listOf(box.x0 to box.y0, box.x1 to box.y0, box.x0 to box.y1, box.x1 to box.y1)
            .map { (x, y) -> (x * a + y * c + e) to (x * b + y * d + f) }
        return PdfBox(corners.minOf { it.first }, corners.minOf { it.second }, corners.maxOf { it.first }, corners.maxOf { it.second })
    }

    companion object {
        val IDENTITY: PdfMatrix = PdfMatrix(1f, 0f, 0f, 1f, 0f, 0f)

        fun translate(x: Float, y: Float): PdfMatrix = PdfMatrix(1f, 0f, 0f, 1f, x, y)

        /** The matrix [values] give, `a b c d e f`, or null if there are not six. */
        fun of(values: List<Float>?): PdfMatrix? = values?.takeIf { it.size == MATRIX_NUMBERS }?.let {
            val (ab, cd, ef) = pointsOf(it)
            PdfMatrix(ab.x, ab.y, cd.x, cd.y, ef.x, ef.y)
        }

        private const val MATRIX_NUMBERS = 6
    }
}

/** A PDF rectangle, its corners ordered as `pdf_to_rect` reads them: x0 and y0 the smaller. */
internal data class PdfBox(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    val width: Float get() = x1 - x0
    val height: Float get() = y1 - y0

    companion object {
        /** The rectangle four [values] give, corners in either order, or null if there are not four. */
        fun of(values: List<Float>?): PdfBox? = values?.takeIf { it.size == RECT_NUMBERS }?.let {
            val (one, other) = pointsOf(it)
            PdfBox(minOf(one.x, other.x), minOf(one.y, other.y), maxOf(one.x, other.x), maxOf(one.y, other.y))
        }
    }
}
