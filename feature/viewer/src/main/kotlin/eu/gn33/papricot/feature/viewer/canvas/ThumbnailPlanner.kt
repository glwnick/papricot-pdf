// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.ui.unit.IntSize
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize

/** Decides which thumbnails the thumbnails panel needs, and how large they are (ADR 0020). */
object ThumbnailPlanner {
    private const val ZOOM_STEP = 0.999f

    /** The thumbnail of [page], of [size], as large as fits [box]; a page too long and thin for it is at least a pixel wide. */
    fun thumbnail(page: Int, size: PageSize, box: IntSize): PlannedImage {
        var zoom = minOf(box.width / size.width, box.height / size.height, RenderRequest.MAX_ZOOM)
        // Rounding the page up to whole pixels may add a row or a column.
        while (size.pixelWidth(zoom) > box.width || size.pixelHeight(zoom) > box.height) zoom *= ZOOM_STEP
        return PlannedImage(PageImageKey.thumbnail(page, zoom), RenderRequest.wholePage(PageIndex(page), size, zoom), size)
    }

    /**
     * The thumbnails for a panel showing the pages [visible], most important first: those on screen, then as many beyond
     * them in the scroll [direction] (1 towards the end of the document, -1 towards the start), then half as many behind.
     * Those on screen are the required ones, with the page [held] over them, if there is one.
     */
    fun plan(visible: IntRange, direction: Int, sizes: List<PageSize>, box: IntSize, held: Int? = null): RenderPlan {
        if (visible.isEmpty() || box.width <= 0 || box.height <= 0) return RenderPlan.EMPTY
        val count = visible.last - visible.first + 1
        val after = visible.last + 1..visible.last + (if (direction > 0) count else count / 2)
        val before = visible.first - 1 downTo visible.first - (if (direction > 0) count / 2 else count)
        val beyond = if (direction > 0) after + before else before + after
        val required = (listOfNotNull(held) + visible).distinct().filter { it in sizes.indices }
        val images = (required + beyond).distinct().filter { it in sizes.indices }.map { thumbnail(it, sizes[it], box) }
        return RenderPlan(images, required.size)
    }
}
