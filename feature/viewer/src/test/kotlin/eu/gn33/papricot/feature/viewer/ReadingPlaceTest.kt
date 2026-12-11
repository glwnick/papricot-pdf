// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.feature.viewer.canvas.Camera
import eu.gn33.papricot.feature.viewer.canvas.CameraAnchor
import eu.gn33.papricot.feature.viewer.canvas.Flow
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode
import eu.gn33.papricot.feature.viewer.canvas.ZoomFit
import org.junit.Test

class ReadingPlaceTest {
    @Test
    fun everyLayoutReadsBackAsItWasWritten() {
        val both = listOf(false, true)
        val modes = Flow.entries.map { LayoutMode(flow = it) }
            .flatMap { mode -> ZoomFit.entries.map { mode.copy(fit = it) } }
            .flatMap { mode -> both.map { mode.copy(twoPages = it) } }
            .flatMap { mode -> both.map { mode.copy(coverAlone = it) } }
            .flatMap { mode -> both.map { mode.copy(rightToLeft = it) } }
        assertThat(modes.map { LayoutWords.read(LayoutWords.write(it)) }).isEqualTo(modes)
    }

    @Test
    fun storedLayoutsKeepTheirMeaning() {
        // These words are in readers' databases: they may gain meanings, but never change the ones they have.
        assertThat(LayoutWords.read("continuous cover-alone")).isEqualTo(LayoutMode())
        assertThat(LayoutWords.read("paged two-pages right-to-left fit-page"))
            .isEqualTo(LayoutMode(Flow.Paged, twoPages = true, coverAlone = false, rightToLeft = true, fit = ZoomFit.Page))
        // A word from a newer version is left out.
        assertThat(LayoutWords.read("paged cover-alone spiral")).isEqualTo(LayoutMode(Flow.Paged))
    }

    @Test
    fun aPlaceReadsBackAsItWasStored() {
        val anchor = CameraAnchor(page = 41, offset = 0.25, centerX = 0.4, topY = 0.1, zoom = 2.5f)
        for (layout in listOf(null, LayoutMode(Flow.Paged))) {
            val place = ReadingPlace(anchor, layout)
            assertThat(ReadingPlace.of(place.toStored())).isEqualTo(place)
        }
    }

    @Test
    fun aDocumentThatLostPagesOpensAtItsLastPageInTheSameLayout() {
        val place = ReadingPlace(CameraAnchor(page = 41, offset = 0.25, zoom = 3f), LayoutMode(Flow.Paged))
        assertThat(place.within(42)).isEqualTo(place)
        assertThat(place.within(10)).isEqualTo(ReadingPlace(CameraAnchor(page = 9, offset = 0.0, zoom = Camera.MIN_ZOOM), place.layout))
    }
}
