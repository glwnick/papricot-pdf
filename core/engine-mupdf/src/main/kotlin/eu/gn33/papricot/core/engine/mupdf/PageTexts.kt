// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.DisplayList
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.PDFAnnotation
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import com.artifex.mupdf.fitz.Story
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import java.util.Locale
import com.artifex.mupdf.fitz.Rect as FitzRect

/**
 * Text added to a page (docs/adr/0079-text-on-pages.md). Until the document is written it is a stamp drawn by the app, with
 * how it was written in an entry of its own ([MARK]), so it can be moved, changed and undone as an annotation can;
 * [settling] makes it part of the page for as long as the document is written.
 *
 * It is laid out by MuPDF's HTML engine, as text boxes are ([TextBoxes]), in a font of [fonts]; what that font has no letters
 * for is written in Android's.
 */
internal class PageTexts(private val document: PDFDocument, private val origin: FitzRect, private val fonts: PageFonts) {
    /**
     * Writes [content] to [annotation], whose text and color are written already: its box, fitted to the text, or as wide as it
     * is unless [fitted], how it looks, and how it was written.
     */
    fun write(annotation: PDFAnnotation, content: AnnotationContent, fitted: Boolean) {
        val style = content.textStyle ?: PageTextStyle()
        val text = RichText.cleaned(content.text)
        val rich = RichText.richTextOf(text)
        val archive = fonts.archiveOf(style)
        val rightToLeft = RichText.rightToLeft(text)
        val css = cssOf(style, content, archive != null, rightToLeft)
        val padding = content.fontSize * PageTextStyle.SIDE_PADDING
        val widest = (content.bounds.width - 2 * padding).coerceAtLeast(content.fontSize)
        val size = TextFitting.fit(TextFitting.Text(rich, css, content.fontSize, archive), widest, narrowed = fitted)
        val width = size.width + 2 * padding
        val height = size.height.coerceAtLeast(content.fontSize * PageTextStyle.LINE_HEIGHT)
        annotation.setIcon(NAME)
        annotation.rect = boxOf(content.bounds, width, height, style.alignment, rightToLeft).toFitz(origin)
        val list = DisplayList(FitzRect(0f, 0f, width, height))
        try {
            val story = Story(rich, css, content.fontSize, archive)
            try {
                val _ = story.place(FitzRect(padding, 0f, width - padding, height + content.fontSize), FitzRect())
                list.drawing { story.draw(it, Matrix.Identity()) }
            } finally {
                story.destroy()
            }
            annotation.setAppearance(list)
        } finally {
            list.destroy()
        }
        annotation.getObject().using { mark(it, content, style) }
    }

    private fun mark(dictionary: PDFObject, content: AnnotationContent, style: PageTextStyle) = document.newDictionary().using { mark ->
        mark.put(FONT, style.font.key)
        mark.put(SIZE, content.fontSize)
        mark.put(BOLD, style.bold)
        mark.put(ITALIC, style.italic)
        mark.put(ALIGNMENT, style.alignment.name)
        dictionary.put(MARK, mark)
    }

    companion object {
        /** The entry of a stamp that is text on the page, with how it is written. */
        private const val MARK = "PapricotText"
        private const val NAME = "PapricotText"
        private const val FONT = "Font"
        private const val SIZE = "Size"
        private const val BOLD = "Bold"
        private const val ITALIC = "Italic"
        private const val ALIGNMENT = "Align"
        private const val FAMILY = "PapricotText"
        private const val BLACK = 0x000000

        /** Whether [annotation], a dictionary, is text on the page. */
        fun isPageText(annotation: PDFObject): Boolean = annotation.get(MARK).using { it.isDictionary }

        /** [content], read as a plain annotation, with how the stamp [annotation] says its text is written. */
        fun read(annotation: PDFAnnotation, content: AnnotationContent): AnnotationContent = annotation.getObject().using { dictionary ->
            dictionary.get(MARK).using { mark ->
                content.copy(
                    fontSize = mark.get(SIZE).using { if (it.isNumber) it.asFloat() else 0f }
                        .takeIf { it.isFinite() && it > 0f }?.coerceAtMost(AnnotationContent.MAX_FONT_SIZE) ?: 0f,
                    textStyle = PageTextStyle(
                        font = PageFont.of(textOf(mark, FONT)) ?: PageFont.DEFAULT,
                        bold = mark.get(BOLD).using { it.isBoolean && it.asBoolean() },
                        italic = mark.get(ITALIC).using { it.isBoolean && it.asBoolean() },
                        alignment = textOf(mark, ALIGNMENT).let { name -> TextAlignment.entries.firstOrNull { it.name == name } }
                            ?: TextAlignment.Start,
                    ),
                ).normalized()
            }
        }

        private fun textOf(mark: PDFObject, key: String): String = mark.get(key).using { if (it.isString) it.asString().orEmpty() else "" }

        /** The box [width] by [height] in place of [bounds], keeping its top and the side, or the middle, the lines stand at. */
        private fun boxOf(bounds: Rect, width: Float, height: Float, alignment: TextAlignment, rightToLeft: Boolean): Rect {
            val left = when (sideOf(alignment, rightToLeft)) {
                "left" -> bounds.left
                "right" -> bounds.right - width
                else -> (bounds.left + bounds.right - width) / 2f
            }
            return Rect(left, bounds.top, left + width, bounds.top + height)
        }

        /** The side the lines stand at, as CSS calls it. */
        private fun sideOf(alignment: TextAlignment, rightToLeft: Boolean): String = when (alignment) {
            TextAlignment.Center -> "center"
            TextAlignment.Start -> if (rightToLeft) "right" else "left"
            TextAlignment.End -> if (rightToLeft) "left" else "right"
        }

        /**
         * The font is given as having just the letters asked for, as MuPDF otherwise takes one of its own for bold ones a font of
         * the reader's does not have.
         */
        private fun cssOf(style: PageTextStyle, content: AnnotationContent, hasFont: Boolean, rightToLeft: Boolean): String {
            val letters = "font-weight:${if (style.bold) "bold" else "normal"};font-style:${if (style.italic) "italic" else "normal"};"
            val family = if (hasFont) FAMILY else substituteFor(style.font)
            val face = if (hasFont) "@font-face{font-family:$FAMILY;src:url(${PageFonts.FILE});$letters}" else ""
            return "$face@page{margin:0} p{margin:0} body{margin:0;white-space:pre-wrap;line-height:${PageTextStyle.LINE_HEIGHT};" +
                "font-family:$family;${letters}font-size:${TextBoxes.number(content.fontSize)}pt;" +
                "color:#%06x;text-align:%s;}".format(Locale.ROOT, content.color ?: BLACK, sideOf(style.alignment, rightToLeft))
        }

        private fun substituteFor(font: PageFont): String = when ((font as? PageFont.Bundled)?.font) {
            BundledFont.Serif -> "serif"
            BundledFont.Mono -> "monospace"
            else -> "sans-serif"
        }
    }
}
