// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class SmartZoomTest {
    // An A4 page with a heading across both columns, two columns of two paragraphs each, and a footnote on the left.
    private val heading = Rect(56f, 50f, 539f, 80f)
    private val left = listOf(Rect(56f, 100f, 280f, 300f), Rect(56f, 310f, 276f, 520f), Rect(56f, 760f, 180f, 780f))
    private val right = listOf(Rect(319f, 100f, 539f, 300f), Rect(320f, 310f, 539f, 520f))
    private val page = listOf(heading) + left + right

    @Test
    fun aTapInAColumnZoomsToThatColumn() {
        assertThat(SmartZoom.columnAt(page, Point(150f, 200f))).isEqualTo(56f..280f)
        assertThat(SmartZoom.columnAt(page, Point(400f, 400f))).isEqualTo(319f..539f)
    }

    @Test
    fun aShortBlockInAColumnZoomsToTheWholeColumn() {
        // The footnote is narrower than the column it sits in.
        assertThat(SmartZoom.columnAt(page, Point(100f, 770f))).isEqualTo(56f..280f)
    }

    @Test
    fun aTapBetweenTwoLinesOrBesideAShortLineStillCounts() {
        assertThat(SmartZoom.columnAt(page, Point(150f, 305f))).isEqualTo(56f..280f)
        assertThat(SmartZoom.columnAt(page, Point(185f, 770f))).isEqualTo(56f..280f)
    }

    @Test
    fun aTapOnABlockAcrossThePageZoomsToItsWidth() {
        // The heading spans both columns; neither column is half of it, so it is its own column.
        assertThat(SmartZoom.columnAt(page, Point(300f, 60f))).isEqualTo(56f..539f)
    }

    @Test
    fun aTapAwayFromTextHasNoColumn() {
        assertThat(SmartZoom.columnAt(page, Point(300f, 650f))).isNull()
        assertThat(SmartZoom.columnAt(emptyList(), Point(300f, 400f))).isNull()
    }
}
