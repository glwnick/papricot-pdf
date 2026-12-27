// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import org.junit.Test

class PageTextRoomTest {
    private fun room(text: String, alignment: TextAlignment, box: Rect = BOX) = PageTextRoom.of(
        AnnotationContent(AnnotationKind.PageText, box, text = text, fontSize = 10f, textStyle = PageTextStyle(alignment = alignment)),
        PageSize(600f, 800f),
    )

    @Test
    fun aLineGrowsAwayFromTheSideItStandsAt() {
        assertThat(room("abc", TextAlignment.Start)).isEqualTo(Rect(200f, 100f, 582f, 114f))
        assertThat(room("abc", TextAlignment.End)).isEqualTo(Rect(18f, 100f, 250f, 114f))
        assertThat(room("שלום", TextAlignment.Start)).isEqualTo(Rect(18f, 100f, 250f, 114f))
        assertThat(room("abc", TextAlignment.Center)).isEqualTo(Rect(18f, 100f, 432f, 114f))
    }

    @Test
    fun linesWrittenApartGrowAndLinesBrokenToFitDoNot() {
        val two = BOX.copy(bottom = 128f)
        assertThat(room("abc\ndef", TextAlignment.Start, two).right).isEqualTo(582f)
        assertThat(room("abc def", TextAlignment.Start, two)).isEqualTo(two)
    }

    @Test
    fun aBoxBeyondThePagesEdgeStaysAsWideAsItIs() {
        val beyond = Rect(590f, 100f, 640f, 114f)
        assertThat(room("abc", TextAlignment.Start, beyond)).isEqualTo(beyond)
        assertThat(room("abc", TextAlignment.Center, beyond)).isEqualTo(beyond)
    }

    private companion object {
        val BOX = Rect(200f, 100f, 250f, 114f)
    }
}
