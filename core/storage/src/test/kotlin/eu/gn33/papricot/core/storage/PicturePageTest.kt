// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import org.junit.Test

class PicturePageTest {
    private val paper = PageSize(200f, 400f)

    @Test
    fun aPictureIsAsLargeAsItCanBeInTheMiddleOfAPageThatLiesTheSameWay() {
        assertThat(PicturePage.fitted(100, 100, paper)).isEqualTo(PicturePage(paper, 0f, 100f, 200f, 200f))
        assertThat(PicturePage.fitted(100, 400, paper)).isEqualTo(PicturePage(paper, 50f, 0f, 100f, 400f))
        assertThat(PicturePage.fitted(4000, 1000, paper)).isEqualTo(PicturePage(PageSize(400f, 200f), 0f, 50f, 400f, 100f))
    }

    @Test
    fun marginsAreKeptWherePagesHaveRoomForThem() {
        assertThat(PicturePage.fitted(100, 100, paper, margin = 20f)).isEqualTo(PicturePage(paper, 20f, 120f, 160f, 160f))
        assertThat(PicturePage.fitted(100, 100, paper, margin = 100f)).isEqualTo(PicturePage.fitted(100, 100, paper))
    }

    @Test
    fun rowsAreWrittenAsTheSmallerDifference() {
        val rows = FilteredRows(width = 2)
        val opaque = 0xFF shl 24
        // The same color twice: nothing changes from the left. Then the same row: nothing changes from above.
        val steps = intArrayOf(opaque or 0x0A141E, opaque or 0x0B161F)
        assertThat(rows.next(steps)).isEqualTo(byteArrayOf(1, 10, 20, 30, 1, 2, 1))
        assertThat(rows.next(steps)).isEqualTo(byteArrayOf(2, 0, 0, 0, 0, 0, 0))
        // What one can see through is white, or halfway to it.
        assertThat(rows.next(intArrayOf(0, 0))).isEqualTo(byteArrayOf(1, -1, -1, -1, 0, 0, 0))
        assertThat(rows.next(intArrayOf(0x80 shl 24, 0x80 shl 24))).isEqualTo(byteArrayOf(1, 127, 127, 127, 0, 0, 0))
    }

    @Test
    fun aDeviceWithLittleMemoryTakesSmallerPictures() {
        val megabyte = 1024L * 1024
        assertThat(PicturePages.maxPixels(512 * megabyte)).isEqualTo(PicturePages.MAX_PIXELS)
        assertThat(PicturePages.maxPixels(96 * megabyte)).isEqualTo(8 * megabyte.toInt())
        assertThat(PicturePages.maxJpegBytes(512 * megabyte)).isEqualTo(32 * megabyte.toInt())
        assertThat(PicturePages.maxJpegBytes(96 * megabyte)).isEqualTo(12 * megabyte.toInt())
    }
}
