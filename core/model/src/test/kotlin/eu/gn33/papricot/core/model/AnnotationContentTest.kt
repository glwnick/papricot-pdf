// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotationContentTest {
    @Test
    fun aTextBoxWithoutAColorOrSizeIsWrittenInBlackAtTheDefaultSize() {
        val box = AnnotationContent(AnnotationKind.FreeText, BOX, text = "Note").normalized()
        assertThat(box.color).isEqualTo(0x000000)
        assertThat(box.fontSize).isEqualTo(AnnotationContent.DEFAULT_FONT_SIZE)
    }

    @Test
    fun aTextBoxKeepsItsOwnColorAndSize() {
        val box = AnnotationContent(AnnotationKind.FreeText, BOX, color = 0xD32F2F, fontSize = 18f).normalized()
        assertThat(box.color).isEqualTo(0xD32F2F)
        assertThat(box.fontSize).isEqualTo(18f)
    }

    @Test
    fun onlyACalloutsLineHasAnEndingAndOnlyAtItsStart() {
        val plain = AnnotationContent(
            AnnotationKind.FreeText,
            BOX,
            lineStart = LineEnding.OpenArrow,
            lineEnd = LineEnding.Circle,
        ).normalized()
        assertThat(plain.lineStart).isEqualTo(LineEnding.None)
        assertThat(plain.lineEnd).isEqualTo(LineEnding.None)

        val callout = plain.copy(callout = Point(20f, 20f), lineStart = LineEnding.OpenArrow, lineEnd = LineEnding.Circle)
            .normalized()
        assertThat(callout.lineStart).isEqualTo(LineEnding.OpenArrow)
        assertThat(callout.lineEnd).isEqualTo(LineEnding.None)
        assertThat(callout.callout).isEqualTo(Point(20f, 20f))
    }

    @Test
    fun otherKindsHaveNoTextSizeOrCallout() {
        val square = AnnotationContent(AnnotationKind.Square, BOX, fontSize = 12f, callout = Point(1f, 1f)).normalized()
        assertThat(square.fontSize).isEqualTo(0f)
        assertThat(square.callout).isNull()
        assertThat(square.color).isNull()
    }

    private companion object {
        val BOX = Rect(72f, 500f, 400f, 520f)
    }
}
