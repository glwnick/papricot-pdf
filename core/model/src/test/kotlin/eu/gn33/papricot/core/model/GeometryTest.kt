// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class GeometryTest {
    @Test
    fun pageIndexIsZeroBasedWithOneBasedNumber() {
        assertThat(PageIndex(0).number).isEqualTo(1)
        assertThat(PageIndex(41).number).isEqualTo(42)
        assertThat(PageIndex(2)).isGreaterThan(PageIndex(1))
        assertThrows(IllegalArgumentException::class.java) { PageIndex(-1) }
    }

    @Test
    fun pagePixelSizeRoundsPartialPixelsUp() {
        val a4 = PageSize(595f, 842f)
        assertThat(a4.pixelWidth(1f)).isEqualTo(595)
        assertThat(a4.pixelHeight(2f)).isEqualTo(1684)
        assertThat(a4.pixelWidth(1.5f)).isEqualTo(893)
        assertThat(a4.pixelWidth(0.01f)).isEqualTo(6)
    }

    @Test
    fun pageSizeMustBePositiveAndFinite() {
        assertThrows(IllegalArgumentException::class.java) { PageSize(0f, 10f) }
        assertThrows(IllegalArgumentException::class.java) { PageSize(10f, -1f) }
        assertThat(PageSize.orNull(10f, 20f)).isEqualTo(PageSize(10f, 20f))
        for ((width, height) in listOf(0f to 1f, 1f to -1f, Float.NaN to 1f, 1f to Float.POSITIVE_INFINITY)) {
            assertThat(PageSize.orNull(width, height)).isNull()
        }
        assertThrows(IllegalArgumentException::class.java) { PageSize(Float.NaN, 10f) }
        assertThrows(IllegalArgumentException::class.java) { PageSize(Float.POSITIVE_INFINITY, 10f) }
    }

    @Test
    fun rectContainsPointsWithExclusiveFarEdges() {
        val rect = Rect(10f, 20f, 30f, 40f)
        assertThat(rect.width).isEqualTo(20f)
        assertThat(rect.height).isEqualTo(20f)
        assertThat(Point(10f, 20f) in rect).isTrue()
        assertThat(Point(29.9f, 39.9f) in rect).isTrue()
        assertThat(Point(30f, 25f) in rect).isFalse()
        assertThat(Point(15f, 40f) in rect).isFalse()
        assertThat(Rect(10f, 20f, 30f, 40f) in rect).isTrue()
        assertThat(Rect(9f, 20f, 30f, 40f) in rect).isFalse()
        assertThat(Rect(5f, 5f, 5f, 9f).isEmpty).isTrue()
    }

    @Test
    fun rectRejectsInvertedOrNonFiniteEdges() {
        assertThrows(IllegalArgumentException::class.java) { Rect(30f, 0f, 10f, 10f) }
        assertThrows(IllegalArgumentException::class.java) { Rect(0f, 10f, 10f, 0f) }
        assertThrows(IllegalArgumentException::class.java) { Rect(0f, 0f, Float.NaN, 10f) }
    }

    @Test
    fun quadBoundsCoverARotatedQuad() {
        // A square rotated by 45 degrees around (10, 10).
        val quad = Quad(Point(10f, 0f), Point(20f, 10f), Point(0f, 10f), Point(10f, 20f))
        assertThat(quad.bounds).isEqualTo(Rect(0f, 0f, 20f, 20f))
        assertThat(Quad.of(Rect(1f, 2f, 3f, 4f)).bounds).isEqualTo(Rect(1f, 2f, 3f, 4f))
    }

    @Test
    fun documentInfoNeedsAtLeastOnePage() {
        assertThat(DocumentInfo(pageCount = 1).metadata).isEqualTo(DocumentMetadata())
        assertThrows(IllegalArgumentException::class.java) { DocumentInfo(pageCount = 0) }
    }
}
