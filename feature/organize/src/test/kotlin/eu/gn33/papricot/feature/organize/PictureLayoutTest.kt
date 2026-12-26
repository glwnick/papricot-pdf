// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

/** The pages pictures are put on (docs/adr/0071-pictures-to-pdf.md). */
class PictureLayoutTest {
    @Test
    fun paperLiesAsThePictureDoesOrAsTheReaderWantsIt() {
        val a4 = PictureLayout(PictureSize.A4)
        assertThat(a4.pageFor(300, 400).size).isEqualTo(A4)
        assertThat(a4.pageFor(400, 300).size).isEqualTo(PageSize(A4.height, A4.width))
        assertThat(a4.copy(direction = PictureDirection.Portrait).pageFor(400, 300).size).isEqualTo(A4)
        val landscape = PictureLayout(PictureSize.Letter, PictureDirection.Landscape)
        assertThat(landscape.pageFor(300, 400).size).isEqualTo(PageSize(792f, 612f))
    }

    @Test
    fun thePictureStaysInsideTheMarginAndKeepsItsShape() {
        val layouts = PictureSize.entries.flatMap { size ->
            PictureDirection.entries.flatMap { direction -> PictureMargin.entries.map { PictureLayout(size, direction, it) } }
        }
        for (layout in layouts) {
            val margin = layout.margin
            for ((width, height) in listOf(4_000 to 3_000, 3_000 to 4_000, 500 to 500, 9_000 to 40, 1 to 1)) {
                val page = layout.pageFor(width, height)
                val name = "$layout, $width by $height"
                assertWithMessage(name).that(page.left).isAtLeast(margin.points - CLOSE)
                assertWithMessage(name).that(page.top).isAtLeast(margin.points - CLOSE)
                assertWithMessage(name).that(page.width + page.left * 2).isWithin(CLOSE).of(page.size.width)
                assertWithMessage(name).that(page.height + page.top * 2).isWithin(CLOSE).of(page.size.height)
                assertWithMessage(name).that(page.width * height).isWithin(page.width * height / 1_000).of(page.height * width)
            }
        }
    }

    @Test
    fun aPageOfThePicturesShapeHasNothingBesideItButTheMargin() {
        val page = PictureLayout(PictureSize.AsPicture, PictureDirection.Landscape, PictureMargin.Small).pageFor(1_000, 2_000)
        assertThat(page.left).isWithin(CLOSE).of(18f)
        assertThat(page.top).isWithin(CLOSE).of(18f)
        assertThat(page.height).isWithin(CLOSE).of(A4.height)
    }

    @Test
    fun aLayoutIsReadAsItWasWritten() {
        val layout = PictureLayout(PictureSize.AsPicture, PictureDirection.Portrait, PictureMargin.Large)
        assertThat(PictureLayout.of(layout.toString())).isEqualTo(layout)
        for (text in listOf("", "A4", "A4 Upright None", "A5 Portrait None")) assertWithMessage(text).that(PictureLayout.of(text)).isNull()
    }

    private companion object {
        const val CLOSE = 0.01f
    }
}
