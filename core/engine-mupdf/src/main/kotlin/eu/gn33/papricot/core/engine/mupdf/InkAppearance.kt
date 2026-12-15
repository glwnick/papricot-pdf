// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.Buffer
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.PDFPage
import eu.gn33.papricot.core.model.AnnotationContent
import java.util.Locale
import com.artifex.mupdf.fitz.Point as FitzPoint
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * The look of ink whose width changes along it (docs/adr/0040-ink.md): its outline, closed shapes filled in its color and
 * opacity, written as its appearance stream in place of the lines MuPDF draws through its ink list.
 *
 * MuPDF keeps an appearance it is given until something about the annotation changes again, which writes its own; so
 * this is written last, after everything else the annotation says. Called inside a journal operation.
 */
internal object InkAppearance {
    /** The graphics state the stream names for an opacity below 1, as MuPDF names its own. */
    private const val STATE = "H"
    private const val RGB_MAX = 255f
    private const val DECIMALS = 3

    /**
     * Gives [annotation] on [page] the look of [content]'s outline, in page coordinates moved by [origin] as
     * [PageAnnotations] moves them, filled in its color at its opacity; its rectangle becomes the outline's bounds.
     */
    fun write(document: PDFDocument, page: PDFPage, origin: FitzRect, annotation: PDFAnnotation, content: AnnotationContent) {
        val toPdf = page.transform.invert()
        val color = content.color ?: 0
        val opacity = content.opacity
        val shapes = content.outline.filter { it.size >= MIN_CORNERS }.map { shape ->
            shape.map { point -> FitzPoint(point.x + origin.x0, point.y + origin.y0).transform(toPdf) }
        }
        if (shapes.isEmpty()) return
        val bounds = boundsOf(shapes.flatten())
        val resources = if (opacity < 1f) opacityResources(document, opacity) else null
        val contents = Buffer()
        try {
            contents.writeBytes(stream(shapes.map { shape -> shape.map { it.x to it.y } }, color, opacity).encodeToByteArray())
            val dictionary = annotation.getObject()
            try {
                // Straight into the dictionary: MuPDF's own way to set a rectangle refuses ink.
                dictionary.put("Rect", bounds)
            } finally {
                dictionary.destroy()
            }
            annotation.setAppearance(bounds, resources, contents)
        } finally {
            contents.destroy()
            resources?.destroy()
        }
    }

    /**
     * The content stream that fills [shapes] (each a list of x, y in the PDF's own coordinates) in [color] at [opacity],
     * with the nonzero rule, as the outline was drawn on screen.
     */
    fun stream(shapes: List<List<Pair<Float, Float>>>, color: Int, opacity: Float): String = buildString {
        if (opacity < 1f) append("/").append(STATE).append(" gs\n")
        val red = (color shr RED_SHIFT and BYTE) / RGB_MAX
        val green = (color shr GREEN_SHIFT and BYTE) / RGB_MAX
        val blue = (color and BYTE) / RGB_MAX
        append(number(red)).append(' ').append(number(green)).append(' ').append(number(blue)).append(" rg\n")
        for (shape in shapes) {
            shape.forEachIndexed { index, (x, y) ->
                append(number(x)).append(' ').append(number(y)).append(if (index == 0) " m\n" else " l\n")
            }
            append("h\n")
        }
        append("f\n")
    }

    /** [value] with at most three decimals and no trailing zeros, as PDF writes numbers (never in exponent form). */
    fun number(value: Float): String {
        val text = String.format(Locale.ROOT, "%.${DECIMALS}f", value).trimEnd('0').trimEnd('.')
        return if (text == "-0") "0" else text
    }

    private fun opacityResources(document: PDFDocument, opacity: Float): PDFObject {
        val resources = document.newDictionary()
        val states = document.newDictionary()
        val state = document.newDictionary()
        val type = document.newName("ExtGState")
        try {
            state.put("Type", type)
            state.put("CA", opacity)
            state.put("ca", opacity)
            states.put(STATE, state)
            resources.put("ExtGState", states)
            return resources
        } finally {
            type.destroy()
            state.destroy()
            states.destroy()
        }
    }

    private fun boundsOf(points: List<FitzPoint>): FitzRect =
        FitzRect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })

    /** A shape needs at least three corners to have an inside. */
    private const val MIN_CORNERS = 3
    private const val BYTE = 0xFF
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
}
