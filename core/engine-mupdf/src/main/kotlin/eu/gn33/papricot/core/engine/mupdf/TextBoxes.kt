// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.DisplayListDevice
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.Story
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.Rect
import java.util.Locale
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Text boxes (FreeText annotations) as the engine writes and reads them (docs/adr/0042-text-boxes.md).
 *
 * Their text is written as rich text too (`/RC`, with its style in `/DS`), which makes MuPDF draw it with its HTML
 * engine: right-to-left text in its order, any script in a font that has it (Android's own, embedded in the file), and
 * CJK in the forms of its language. The box is fitted to the text laid out by that same engine ([Story]), with the style
 * MuPDF lays it out with, so its text never runs out of it.
 */
internal object TextBoxes {
    /**
     * Writes [content]'s text, style, box (fitted to its text unless not [fitted]) and callout to [annotation]; its border
     * width and text are written already.
     */
    fun write(annotation: PDFAnnotation, content: AnnotationContent, origin: FitzRect, fitted: Boolean = true) {
        val text = RichText.cleaned(content.text)
        val style = styleOf(content, text)
        annotation.setDefaultAppearance(FONT, content.fontSize, rgbFloats(content.color ?: BLACK))
        writeStyle(annotation, style)
        annotation.setRichContents(text, RichText.richTextOf(text))
        annotation.rect = (if (fitted) fit(content, text) else content.bounds).toFitz(origin)
        val callout = content.callout
        if (callout == null) {
            if (annotation.calloutLine.orEmpty().isNotEmpty()) annotation.setCalloutLine()
            if (annotation.intent == PDFAnnotation.IT_FREETEXT_CALLOUT) annotation.intent = PDFAnnotation.IT_DEFAULT
        } else {
            annotation.intent = PDFAnnotation.IT_FREETEXT_CALLOUT
            annotation.calloutPoint = callout.toFitz(origin)
            annotation.calloutStyle = AnnotationValues.styleOf(content.lineStart)
        }
    }

    /**
     * Writes [style] as [annotation]'s `/DS`, through its dictionary: the binding's `setRichDefaults` has no native method
     * (it is named `setRichDefault` there, docs/adr/0002-mupdf-binding-coverage.md). The style is ASCII, so a byte string.
     */
    private fun writeStyle(annotation: PDFAnnotation, style: String) {
        val dictionary = annotation.getObject()
        try {
            dictionary.put(STYLE, style)
        } finally {
            dictionary.destroy()
        }
    }

    /** [content], read as a plain annotation, with what [annotation] says as a text box. */
    fun read(annotation: PDFAnnotation, content: AnnotationContent, origin: FitzRect): AnnotationContent {
        val look = annotation.defaultAppearance
        val line = annotation.calloutLine.orEmpty()
        return content.copy(
            color = look?.color?.let(AnnotationValues::rgbOf) ?: BLACK,
            interiorColor = AnnotationValues.rgbOf(annotation.color),
            fontSize = look?.size?.takeIf { it.isFinite() && it > 0f }?.coerceAtMost(AnnotationContent.MAX_FONT_SIZE)
                ?: AnnotationContent.DEFAULT_FONT_SIZE,
            callout = line.firstOrNull()?.toModel(origin),
            lineStart = if (line.isEmpty()) LineEnding.None else AnnotationValues.endingOf(annotation.calloutStyle),
            lineEnd = LineEnding.None,
        )
    }

    /**
     * The box [text] fits in from [content]'s bounds, laid out as MuPDF lays it out: inside a border of the box's border
     * width, with as much again of padding, `pdf_write_free_text_appearance` and `write_rich_content` in
     * `pdf-appearance.c` lay out text in `2b` to `w - 4b` across and from `2b` down.
     */
    private fun fit(content: AnnotationContent, text: String): Rect {
        val size = content.fontSize
        val inset = PADDING_BORDERS * content.borderWidth
        val css = cssOf(styleOf(content, text))
        val rich = RichText.richTextOf(text)
        val widest = (content.bounds.width - inset - HORIZONTAL_PADDINGS * inset).coerceAtLeast(size)
        val laidOut = layOut(rich, css, size, widest)
        // As wide as its longest line, and a little more, so that no word moves to the next line at that width.
        var width = (laidOut.inkWidth + size * WIDTH_SLACK).coerceIn(size, widest)
        if (width < widest && layOut(rich, css, size, width).height > laidOut.height + HEIGHT_TOLERANCE) width = widest
        val boxWidth = width + inset + HORIZONTAL_PADDINGS * inset
        val boxHeight = laidOut.height.coerceAtLeast(size * LINE_HEIGHT) + 2 * inset
        val bounds = content.bounds
        val left = if (RichText.rightToLeft(text)) bounds.right - boxWidth else bounds.left
        return Rect(left, bounds.top, left + boxWidth, bounds.top + boxHeight)
    }

    /** How high [rich] is laid out [width] points wide in [css] at [size], and how wide its ink is. */
    private fun layOut(rich: String, css: String, size: Float, width: Float): LaidOut {
        val story = Story(rich, css, size)
        try {
            val filled = FitzRect()
            val _ = story.place(FitzRect(0f, 0f, width, UNBOUNDED), filled)
            val list = DisplayList(FitzRect(0f, 0f, width, UNBOUNDED))
            try {
                val device = DisplayListDevice(list)
                try {
                    story.draw(device, Matrix.Identity())
                    device.close()
                } finally {
                    device.destroy()
                }
                val height = if (filled.isEmpty) 0f else filled.y1 - filled.y0
                return LaidOut(height, linesWidth(list))
            } finally {
                list.destroy()
            }
        } finally {
            story.destroy()
        }
    }

    /** How wide the lines drawn in [list] are, from the start of the first to the end of the last across. */
    private fun linesWidth(list: DisplayList): Float {
        val text = list.toStructuredText()
        try {
            val lines = text.blocks.orEmpty().flatMap { it.lines.orEmpty().asList() }.map { it.bbox }
            if (lines.isEmpty()) return 0f
            return lines.maxOf { it.x1 } - lines.minOf { it.x0 }
        } finally {
            text.destroy()
        }
    }

    private class LaidOut(val height: Float, val inkWidth: Float)

    /** The style of [content]'s [text] as `/DS` gives it: as MuPDF writes one for a text box without rich text. */
    private fun styleOf(content: AnnotationContent, text: String): String =
        "font-family:$FONT_FAMILY;font-size:${number(content.fontSize)}pt;color:#%06x;text-align:%s;"
            .format(Locale.ROOT, content.color ?: BLACK, if (RichText.rightToLeft(text)) "right" else "left")

    /** What MuPDF lays rich text out with: its own style (`write_rich_content`), then the box's. */
    private fun cssOf(style: String) = "$MUPDF_CSS body{$style}"

    /** [value] as `%g` writes it for the sizes used here: without a fraction when it has none. */
    private fun number(value: Float): String =
        if (value == value.toInt().toFloat()) value.toInt().toString() else value.toBigDecimal().stripTrailingZeros().toPlainString()

    private fun rgbFloats(rgb: Int) = floatArrayOf(
        (rgb shr RED_SHIFT and BYTE) / BYTE.toFloat(),
        (rgb shr GREEN_SHIFT and BYTE) / BYTE.toFloat(),
        (rgb and BYTE) / BYTE.toFloat(),
    )

    /** The default appearance's font, which MuPDF names Helvetica in rich text. */
    private const val FONT = "Helv"
    private const val FONT_FAMILY = "Helvetica"
    private const val STYLE = "DS"

    /** The style MuPDF lays out rich text with before a box's own (`write_rich_content`). */
    private const val MUPDF_CSS = "@page{margin:0} body{margin:0;line-height:1.2;white-space:pre-wrap;} p{margin:0}"

    /** The padding, in border widths, around a box's text, and how much of it MuPDF counts again across. */
    private const val PADDING_BORDERS = 2f
    private const val HORIZONTAL_PADDINGS = 2f

    private const val LINE_HEIGHT = 1.2f
    private const val WIDTH_SLACK = 0.25f
    private const val HEIGHT_TOLERANCE = 0.01f
    private const val UNBOUNDED = 100_000f

    private const val BLACK = 0x000000
    private const val BYTE = 0xFF
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
}
