// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabelStyle
import eu.gn33.papricot.core.model.PageLabels
import org.junit.Test

class PageCounterTest {
    /** Ten preface pages "i" to "x", the text numbered from 1, and an appendix "A-1" on. */
    private val book = PageLabels.of(
        listOf(
            PageLabelRange(PageIndex(0), PageLabelStyle.LowerRoman),
            PageLabelRange(PageIndex(10), PageLabelStyle.Decimal),
            PageLabelRange(PageIndex(290), PageLabelStyle.Decimal, prefix = "A-"),
        ),
        pageCount = 300,
    )

    @Test
    fun pageNumbersNeedNoLabel() {
        val numbers = PageLabels.numbers(340)
        assertThat(ownLabel(0, numbers)).isNull()
        assertThat(ownLabel(11, numbers)).isNull()
        assertThat(ownLabel(339, numbers)).isNull()
    }

    @Test
    fun theDocumentsOwnLabelsShowWhereTheyAreNotThePageNumber() {
        assertThat(ownLabel(3, book)).isEqualTo("iv")
        assertThat(ownLabel(10, book)).isEqualTo("1")
        assertThat(ownLabel(294, book)).isEqualTo("A-5")
    }

    @Test
    fun aLabelThatIsThePageNumberIsLeftOut() {
        // An unlabeled cover, then numbers that go on from it: no page says more than its number.
        val restart = PageLabels.of(
            listOf(PageLabelRange(PageIndex(0), PageLabelStyle.None), PageLabelRange(PageIndex(1), PageLabelStyle.Decimal, start = 2)),
            pageCount = 20,
        )
        assertThat(ownLabel(0, restart)).isNull()
        assertThat(ownLabel(1, restart)).isNull()
        assertThat(ownLabel(19, restart)).isNull()
    }

    @Test
    fun thePillsPiecesMeetOnWholePixelsAndFillItsWidth() {
        for (diameter in listOf(24, 25, 48)) {
            for (width in listOf(diameter, diameter + 1, 97, 200)) {
                val pieces = PillPieces.of(width, diameter)
                assertThat(pieces.middleStart).isEqualTo(pieces.startWidth)
                assertThat(pieces.endStart).isEqualTo(pieces.middleStart + pieces.middleWidth)
                assertThat(pieces.endStart + diameter - pieces.startWidth).isEqualTo(width)
            }
        }
    }

    @Test
    fun aPillNoWiderThanItsDiscIsTheDisc() {
        assertThat(PillPieces.of(width = 24, diameter = 24)).isEqualTo(PillPieces(12, 12, 0, 12))
        assertThat(PillPieces.of(width = 10, diameter = 25)).isEqualTo(PillPieces(12, 12, 0, 12))
    }

    @Test
    fun theCounterIsCenteredOnTheThumbAndStaysOnTheTrack() {
        assertThat(besideThumb(thumbTop = 100, thumbHeight = 56, itemHeight = 24, trackHeight = 1000)).isEqualTo(116)
        // At either end of the track the thumb is taller than the counter, so it stays centered.
        assertThat(besideThumb(thumbTop = 0, thumbHeight = 56, itemHeight = 24, trackHeight = 1000)).isEqualTo(16)
        assertThat(besideThumb(thumbTop = 944, thumbHeight = 56, itemHeight = 24, trackHeight = 1000)).isEqualTo(960)
        // An item taller than the thumb (a large font, or the bubble) is kept inside the track.
        assertThat(besideThumb(thumbTop = 0, thumbHeight = 56, itemHeight = 160, trackHeight = 1000)).isEqualTo(0)
        assertThat(besideThumb(thumbTop = 944, thumbHeight = 56, itemHeight = 160, trackHeight = 1000)).isEqualTo(840)
        assertThat(besideThumb(thumbTop = 0, thumbHeight = 56, itemHeight = 160, trackHeight = 100)).isEqualTo(0)
    }
}
