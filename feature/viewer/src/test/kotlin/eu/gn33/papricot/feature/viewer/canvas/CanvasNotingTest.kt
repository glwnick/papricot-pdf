// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.NoteIcon
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class CanvasNotingTest {
    private val noting = CanvasNoting(STYLE, draft = null, pending = emptyList()) {}

    @Test
    fun aNoteIsPlacedAroundTheTapInTheToolsStyle() {
        assertThat(noting.placedAt(1, PAGE, Point(100f, 200f))).isEqualTo(PlacedNote(1, Rect(92f, 192f, 108f, 208f), STYLE))
    }

    @Test
    fun aNoteTappedAtTheEdgeStaysOnThePage() {
        assertThat(noting.placedAt(0, PAGE, Point(2f, 790f)).bounds).isEqualTo(Rect(0f, 776f, 16f, 792f))
        assertThat(noting.placedAt(0, PAGE, Point(611f, 1f)).bounds).isEqualTo(Rect(596f, 0f, 612f, 16f))
    }

    @Test
    fun aNoteOnATinyPageIsAsLargeAsThePage() {
        assertThat(noting.placedAt(0, PageSize(12f, 30f), Point(6f, 15f)).bounds).isEqualTo(Rect(0f, 9f, 12f, 21f))
    }

    @Test
    fun theIconIsWhiteOnlyOnDarkColors() {
        assertThat(NoteLook.isDark(0x000000)).isTrue()
        assertThat(NoteLook.isDark(0x1A237E)).isTrue()
        assertThat(NoteLook.isDark(0x1565C0)).isFalse()
        assertThat(NoteLook.isDark(0xFFEB3B)).isFalse()
        assertThat(NoteLook.isDark(0xD32F2F)).isFalse()
        assertThat(NoteLook.isDark(0xFFFFFF)).isFalse()
    }

    private companion object {
        val PAGE = PageSize(612f, 792f)
        val STYLE = NoteStyle(NoteIcon.Help, 0xFFEB3B, 0.75f)
    }
}
