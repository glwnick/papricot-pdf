// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import eu.gn33.papricot.feature.viewer.canvas.startsRightToLeft
import kotlin.math.roundToInt

/** How far text on a page may reach once it is changed (docs/adr/0079-text-on-pages.md). */
internal object PageTextRoom {
    /**
     * The box [content] has on a page of [size], with room to grow away from the side its lines stand at, up to the page's edge.
     * Text whose lines were broken to fit its box keeps the box, as its width was chosen.
     */
    fun of(content: AnnotationContent, size: PageSize): Rect {
        val box = content.bounds
        val lines = (box.height / (content.fontSize * PageTextStyle.LINE_HEIGHT)).roundToInt()
        if (lines > content.text.count { it == '\n' } + 1) return box
        val margin = minOf(MARGIN, size.width / MARGIN_SHARE)
        val left = minOf(box.left, margin)
        val right = maxOf(box.right, size.width - margin)
        val alignment = content.textStyle?.alignment ?: TextAlignment.Start
        val startsAtLeft = startsRightToLeft(content.text) != true
        return when {
            alignment == TextAlignment.Center -> minOf(
                box.left - left,
                right - box.right
            ).let { box.copy(left = box.left - it, right = box.right + it) }
            (alignment == TextAlignment.Start) == startsAtLeft -> box.copy(right = right)
            else -> box.copy(left = left)
        }
    }

    /** How far from the page's edge text stays that was not put there: less on a narrow page. */
    private const val MARGIN = 18f
    private const val MARGIN_SHARE = 16f
}
