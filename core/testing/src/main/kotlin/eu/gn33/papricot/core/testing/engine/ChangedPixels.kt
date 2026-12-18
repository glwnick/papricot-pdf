// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A page rendered whole; [changedPixels] since the image before it. */
internal class PageImage(val width: Int, val height: Int, val bytes: ByteArray, val changedPixels: Int = 0) {
    fun channel(x: Int, y: Int, channel: Int): Int = bytes[(y * width + x) * 4 + channel].toInt() and 0xFF
}

/**
 * What the viewer relies on to render again only what an edit changed (docs/adr/0048-editing-performance.md), at a zoom
 * where pixels fall between points: every pixel a step changed is within [PageChange.SMOOTHED_EDGE_PIXELS] of an area
 * it reports, and the box around them, rendered alone, is the page's.
 */
internal object ChangedPixels {
    /** A zoom at which the edges of most areas fall inside pixels. */
    const val ZOOM = 1.37f

    /** One of the 15 rows of samples with which MuPDF smooths an edge, in levels of 255 per channel. */
    private const val SMOOTHING_LEVELS = 17

    /** At most one channel in this many of a region rendered alone is more than a level from the page's. */
    private const val MOSTLY_SAME_SHARE = 50

    suspend fun wholePage(session: DocumentSession, page: PageIndex): PageImage =
        session.render(RenderRequest.wholePage(page, session.pageSize(page), ZOOM)).use { PageImage(it.width, it.height, it.bytes()) }

    /** Checks what [result] changed on [page] since [before], and returns the page now. */
    suspend fun assertOnlyNearItsAreas(
        session: DocumentSession,
        page: PageIndex,
        before: PageImage,
        result: EditResult,
        what: String,
    ): PageImage {
        val after = wholePage(session, page)
        val boxes = result.changes.filter { it.page == page }.flatMap { it.areas }.map(::boxAround)
        val changed = countChanged(before, after) { x, y ->
            assertWithMessage("$what changed pixel ($x, $y), outside $boxes").that(boxes.any { it.holds(x, y) }).isTrue()
        }
        if (changed == 0) return after
        val union = boxes.reduce { a, b ->
            PixelBox(
                min(a.left, b.left),
                min(a.top, b.top),
                max(a.right, b.right),
                max(a.bottom, b.bottom)
            )
        }
        val left = max(0, union.left)
        val top = max(0, union.top)
        val region = PixelRegion(left, top, min(after.width, union.right) - left, min(after.height, union.bottom) - top)
        session.render(RenderRequest(page, ZOOM, region)).use { assertRenderedAloneAsOnThePage(it.bytes(), region, after, what) }
        return PageImage(after.width, after.height, after.bytes, changed)
    }

    /** How many pixels differ between [before] and [after], each handed to [each]. */
    /** The pixels of [area] at [ZOOM], and those that smoothing its edges reaches. */
    private fun boxAround(area: Rect): PixelBox {
        val margin = PageChange.SMOOTHED_EDGE_PIXELS
        return PixelBox(
            floor(area.left * ZOOM).toInt() - margin,
            floor(area.top * ZOOM).toInt() - margin,
            ceil(area.right * ZOOM).toInt() + margin,
            ceil(area.bottom * ZOOM).toInt() + margin,
        )
    }

    private inline fun countChanged(before: PageImage, after: PageImage, each: (x: Int, y: Int) -> Unit): Int {
        var changed = 0
        for (y in 0 until after.height) {
            for (x in 0 until after.width) {
                if ((0 until 4).all { before.channel(x, y, it) == after.channel(x, y, it) }) continue
                changed++
                each(x, y)
            }
        }
        return changed
    }

    /**
     * MuPDF cuts what it draws at a region's border, which moves a smoothed edge crossing it by up to one of its rows of
     * samples: a few pixels along such edges are a little lighter or darker, as where tiles meet (ADR 0009).
     */
    private fun assertRenderedAloneAsOnThePage(alone: ByteArray, region: PixelRegion, page: PageImage, what: String) {
        var apart = 0L
        for (y in 0 until region.height) {
            for (x in 0 until region.width * 4) {
                val difference = abs(
                    (alone[y * region.width * 4 + x].toInt() and 0xFF) - page.channel(region.left + x / 4, region.top + y, x % 4)
                )
                if (difference <= 1) continue
                apart++
                assertWithMessage("$what: pixel (${region.left + x / 4}, ${region.top + y}) of $region rendered alone")
                    .that(difference).isAtMost(SMOOTHING_LEVELS)
            }
        }
        assertWithMessage("$what: channels of $region rendered alone more than a level apart").that(apart)
            .isAtMost(region.pixelCount * 4 / MOSTLY_SAME_SHARE)
    }

    /** Pixels from [left] and [top] up to [right] and [bottom], those excluded. */
    private data class PixelBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun holds(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
    }
}
