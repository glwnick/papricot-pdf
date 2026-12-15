// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.input.pointer.PointerType
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class CanvasDrawingTest {
    @Test
    fun aStylusAlwaysDrawsAndFingersMiceAndUnknownPointersOnlyWithoutStylusOnly() {
        val everything = drawing(stylusOnly = false)
        assertThat(everything.draws(PointerType.Stylus)).isTrue()
        assertThat(everything.draws(PointerType.Touch)).isTrue()
        assertThat(everything.draws(PointerType.Mouse)).isTrue()
        assertThat(everything.draws(PointerType.Eraser)).isFalse()
        assertThat(everything.draws(PointerType.Unknown)).isTrue()

        val stylus = drawing(stylusOnly = true)
        assertThat(stylus.draws(PointerType.Stylus)).isTrue()
        assertThat(stylus.draws(PointerType.Touch)).isFalse()
        assertThat(stylus.draws(PointerType.Mouse)).isFalse()
        assertThat(stylus.draws(PointerType.Unknown)).isFalse()
        assertThat(stylus.draws(PointerType.Eraser)).isFalse()
    }

    @Test
    fun aStrokesBoundsTakeHalfItsWidthBeyondItsPoints() {
        val points = listOf(Point(10f, 40f), Point(30f, 20f), Point(20f, 50f))
        assertThat(strokeBounds(points, width = 4f)).isEqualTo(Rect(8f, 18f, 32f, 52f))
        // A single point is a dot as wide as the stroke.
        assertThat(strokeBounds(listOf(Point(5f, 5f)), width = 2f)).isEqualTo(Rect(4f, 4f, 6f, 6f))
    }

    private fun drawing(stylusOnly: Boolean) = CanvasDrawing(StrokeStyle(0, 2f, 1f), stylusOnly, PendingDrawings(), onStroke = {})
}
