// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFAnnotation
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import java.time.Instant
import java.util.Date
import kotlin.math.roundToInt

/** How MuPDF's annotation values become the engine API's, and back (ADR 0035). */
internal object AnnotationValues {
    /** Counted before the points are read, so a file with millions of them costs no memory for them. */
    fun pointCountOf(annotation: PDFAnnotation): Long {
        var count = 0L
        if (annotation.hasQuadPoints()) count += annotation.quadPointCount.toLong() * CORNERS_PER_QUAD
        if (annotation.hasInkList()) {
            for (stroke in 0 until annotation.inkListCount) count += annotation.getInkListStrokeCount(stroke)
        }
        if (annotation.hasVertices()) count += annotation.vertexCount
        return count
    }

    /** Links, pop-up windows and form fields: annotations in the file, but not marks a reader makes. */
    val UNREPORTED: Set<Int> = setOf(PDFAnnotation.TYPE_LINK, PDFAnnotation.TYPE_POPUP, PDFAnnotation.TYPE_WIDGET)

    private val KINDS: Map<Int, AnnotationKind> = mapOf(
        PDFAnnotation.TYPE_TEXT to AnnotationKind.Text,
        PDFAnnotation.TYPE_FREE_TEXT to AnnotationKind.FreeText,
        PDFAnnotation.TYPE_LINE to AnnotationKind.Line,
        PDFAnnotation.TYPE_SQUARE to AnnotationKind.Square,
        PDFAnnotation.TYPE_CIRCLE to AnnotationKind.Circle,
        PDFAnnotation.TYPE_POLYGON to AnnotationKind.Polygon,
        PDFAnnotation.TYPE_POLY_LINE to AnnotationKind.PolyLine,
        PDFAnnotation.TYPE_HIGHLIGHT to AnnotationKind.Highlight,
        PDFAnnotation.TYPE_UNDERLINE to AnnotationKind.Underline,
        PDFAnnotation.TYPE_SQUIGGLY to AnnotationKind.Squiggly,
        PDFAnnotation.TYPE_STRIKE_OUT to AnnotationKind.StrikeOut,
        PDFAnnotation.TYPE_REDACT to AnnotationKind.Redact,
        PDFAnnotation.TYPE_STAMP to AnnotationKind.Stamp,
        PDFAnnotation.TYPE_CARET to AnnotationKind.Caret,
        PDFAnnotation.TYPE_INK to AnnotationKind.Ink,
        PDFAnnotation.TYPE_FILE_ATTACHMENT to AnnotationKind.FileAttachment,
    )

    /** What MuPDF returns for a date the file does not hold or cannot be read: -1 seconds. */
    private const val NO_DATE_MS = -1_000L

    private const val CHANNEL_MAX = 255
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val GRAY = 1
    private const val RGB = 3
    private const val CMYK = 4
    private const val BLACK = 3

    fun kindOf(annotation: PDFAnnotation): AnnotationKind {
        val kind = KINDS[annotation.type] ?: AnnotationKind.Other
        val isPageText = kind == AnnotationKind.Stamp && annotation.getObject().using(PageTexts::isPageText)
        return if (isPageText) AnnotationKind.PageText else kind
    }

    /** Text on the page is a stamp to MuPDF ([PageTexts]). */
    fun typeOf(kind: AnnotationKind): Int =
        if (kind == AnnotationKind.PageText) PDFAnnotation.TYPE_STAMP else KINDS.entries.first { it.value == kind }.key

    /** The line ending MuPDF numbers [style]; an unknown one is none. */
    fun endingOf(style: Int): LineEnding = ENDINGS[style] ?: LineEnding.None

    /** MuPDF's number for [ending]. */
    fun styleOf(ending: LineEnding): Int = ENDINGS.entries.first { it.value == ending }.key

    private val ENDINGS: Map<Int, LineEnding> = mapOf(
        PDFAnnotation.LINE_ENDING_NONE to LineEnding.None,
        PDFAnnotation.LINE_ENDING_SQUARE to LineEnding.Square,
        PDFAnnotation.LINE_ENDING_CIRCLE to LineEnding.Circle,
        PDFAnnotation.LINE_ENDING_DIAMOND to LineEnding.Diamond,
        PDFAnnotation.LINE_ENDING_OPEN_ARROW to LineEnding.OpenArrow,
        PDFAnnotation.LINE_ENDING_CLOSED_ARROW to LineEnding.ClosedArrow,
        PDFAnnotation.LINE_ENDING_BUTT to LineEnding.Butt,
        PDFAnnotation.LINE_ENDING_R_OPEN_ARROW to LineEnding.ReversedOpenArrow,
        PDFAnnotation.LINE_ENDING_R_CLOSED_ARROW to LineEnding.ReversedClosedArrow,
        PDFAnnotation.LINE_ENDING_SLASH to LineEnding.Slash,
    )

    /** The id of [annotation]: the number of its object; null if it has none. */
    fun idOf(annotation: PDFAnnotation): AnnotationId? {
        val dictionary = annotation.getObject()
        try {
            return if (dictionary.isIndirect) dictionary.asIndirect().takeIf { it > 0 }?.let(::AnnotationId) else null
        } finally {
            dictionary.destroy()
        }
    }

    fun instantOf(date: Date?): Instant? = date?.time?.takeIf { it != NO_DATE_MS }?.let(Instant::ofEpochMilli)

    /** A color as opaque RGB: gray, RGB and CMYK as PDF converts them by default; null for none. */
    fun rgbOf(color: FloatArray?): Int? {
        val components = color?.map { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f } ?: return null
        val channels = when (components.size) {
            GRAY -> List(RGB) { components[0] }
            RGB -> components
            CMYK -> List(RGB) { 1 - minOf(1f, components[it] + components[BLACK]) }
            else -> return null
        }.map { (it * CHANNEL_MAX).roundToInt() }
        return (channels[0] shl RED_SHIFT) or (channels[1] shl GREEN_SHIFT) or channels[2]
    }

    /** [rgb] as MuPDF's RGB components; none for no color. */
    fun colorOf(rgb: Int?): FloatArray {
        if (rgb == null) return FloatArray(0)
        val max = CHANNEL_MAX.toFloat()
        return floatArrayOf(
            (rgb shr RED_SHIFT and CHANNEL_MAX) / max,
            (rgb shr GREEN_SHIFT and CHANNEL_MAX) / max,
            (rgb and CHANNEL_MAX) / max
        )
    }

    private const val CORNERS_PER_QUAD = 4
}
