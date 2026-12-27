// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment

/**
 * Text added to pages as the fake engine has it (docs/adr/0079-text-on-pages.md): an annotation of a kind of its own until the
 * document is written, which makes it text of its page, line by line. Every font is as wide as any other.
 */
internal object FakePageTexts {
    /** [content] in a box that fits its text, as a real engine fits it: as wide as it is given unless [narrowed]. */
    fun fitted(content: AnnotationContent, narrowed: Boolean = true): AnnotationContent {
        val kept = content.normalized()
        val padding = 2 * kept.fontSize * PageTextStyle.SIDE_PADDING
        val widest = (kept.bounds.width - padding).coerceAtLeast(kept.fontSize)
        val lines = FakeTextBoxes.linesOf(kept.text, kept.fontSize, widest)
        val inner = if (narrowed) FakeTextBoxes.widthOf(lines, kept.fontSize).coerceIn(kept.fontSize, widest) else widest
        val width = inner + padding
        val left = leftOf(kept, width)
        val height = lines.size * kept.fontSize * PageTextStyle.LINE_HEIGHT
        return kept.copy(bounds = Rect(left, kept.bounds.top, left + width, kept.bounds.top + height))
    }

    /** This page as the document is written: its added text part of it. */
    fun settled(page: FakePage): FakePage {
        val texts = page.annotations.filter(::isPageText)
        return if (texts.isEmpty()) {
            page
        } else {
            page.copy(
                annotations = page.annotations - texts.toSet(),
                text = page.text + texts.flatMap(::runsOf)
            )
        }
    }

    fun isPageText(annotation: Annotation): Boolean = annotation.content.kind == AnnotationKind.PageText

    private fun runsOf(annotation: Annotation): List<FakeTextRun> = with(annotation.content) {
        val lineHeight = fontSize * PageTextStyle.LINE_HEIGHT
        FakeTextBoxes.linesOf(text, fontSize, bounds.width - 2 * fontSize * PageTextStyle.SIDE_PADDING).mapIndexedNotNull { index, line ->
            val top = bounds.top + index * lineHeight
            val place = Rect(bounds.left, top, bounds.right, top + lineHeight)
            if (line.isEmpty()) null else FakeTextRun(line, place, rightToLeft = FakeTextBoxes.startsRightToLeft(line))
        }
    }

    private fun leftOf(content: AnnotationContent, width: Float): Float {
        val isAtLeft = (content.textStyle?.alignment == TextAlignment.Start) != FakeTextBoxes.startsRightToLeft(content.text)
        return when {
            content.textStyle?.alignment == TextAlignment.Center -> (content.bounds.left + content.bounds.right - width) / 2
            isAtLeft -> content.bounds.left
            else -> content.bounds.right - width
        }
    }
}
