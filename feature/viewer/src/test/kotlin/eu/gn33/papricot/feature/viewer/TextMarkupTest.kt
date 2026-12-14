// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.settings.AnnotatingTool
import eu.gn33.papricot.core.settings.ToolStyle
import org.junit.Test

class TextMarkupTest {
    @Test
    fun aMarkIsAnAnnotationOverItsQuadsInItsToolsStyle() {
        val quads = listOf(Quad.of(Rect(10f, 100f, 300f, 114f)), Quad.of(Rect(10f, 116f, 120f, 130f)))
        val content = markContent(AnnotationKind.Underline, quads, ToolStyle(0x1565C0, 1f, 0.75f), author = "Alex")
        assertThat(content).isEqualTo(
            AnnotationContent(
                kind = AnnotationKind.Underline,
                bounds = Rect(10f, 100f, 300f, 130f),
                color = 0x1565C0,
                opacity = 0.75f,
                author = "Alex",
                quads = quads,
            ),
        )
    }

    @Test
    fun aMarkKeepsAsManyQuadsAsAnAnnotationHolds() {
        val quads = List(AnnotationContent.MAX_POINTS) { Quad.of(Rect(0f, it.toFloat(), 10f, it + 1f)) }
        val content = markContent(AnnotationKind.Highlight, quads, AnnotatingTool.TextHighlight.shipped, author = "")
        assertThat(content.pointCount).isEqualTo(AnnotationContent.MAX_POINTS)
    }

    @Test
    fun eachMarkIsMadeByAToolThatMarksText() {
        for (mark in TextMark.entries) {
            assertThat(mark.tool.marksText).isTrue()
            assertThat(TextMark.of(mark.tool)).isEqualTo(mark)
        }
        assertThat(TextMark.of(AnnotatingTool.Pen)).isEqualTo(TextMark.Highlight)
    }
}
