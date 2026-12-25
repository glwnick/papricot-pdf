// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

/** The images [cache] has of [page], in the order they are drawn in at [viewZoom]. */
internal fun pageImagesOf(cache: PageImageCache<ImageBitmap>, page: Int, viewZoom: Float): List<PageImageKey> {
    val rendered = cache.keysOf(page)
    // The thumbnail stands in until the page's own image is there (ADR 0020).
    val whole = rendered.any { it.isBase }
    return rendered.filterNot { whole && it.isThumbnail }.sortedWith(compareBy({ drawOrder(it, viewZoom) }, { it.zoom }))
}

/** Draws the images of [keys] from [cache] where they belong on the page, through [filter] if there is one. */
internal fun DrawScope.drawImages(
    keys: List<PageImageKey>,
    cache: PageImageCache<ImageBitmap>,
    geometry: PageGeometry,
    filter: ColorFilter?
) {
    translate(geometry.contentLeft.toFloat(), geometry.contentTop.toFloat()) {
        for (key in keys) {
            val image = cache[key] ?: continue
            val (offset, size) = if (key.isBase || key.isThumbnail) {
                IntOffset.Zero to IntSize(geometry.pageWidth, geometry.pageHeight)
            } else {
                val scale = geometry.pointScale / key.zoom
                val left = (key.column * RenderPlanner.TILE_SIZE * scale).roundToInt()
                val top = (key.row * RenderPlanner.TILE_SIZE * scale).roundToInt()
                val right = ((key.column * RenderPlanner.TILE_SIZE + image.width) * scale).roundToInt()
                val bottom = ((key.row * RenderPlanner.TILE_SIZE + image.height) * scale).roundToInt()
                IntOffset(left, top) to IntSize(right - left, bottom - top)
            }
            val exact = size.width == image.width && size.height == image.height
            val quality = if (exact) FilterQuality.None else FilterQuality.Low
            drawImage(image, dstOffset = offset, dstSize = size, colorFilter = filter, filterQuality = quality)
            // What changed since, in the image's own pixels, so each falls exactly on the pixels it replaces (ADR 0048).
            val patches = cache.patchesOf(key)
            withTransform({
                translate(offset.x.toFloat(), offset.y.toFloat())
                scale(size.width / image.width.toFloat(), size.height / image.height.toFloat(), pivot = Offset.Zero)
            }) {
                for (patch in patches) {
                    val at = IntOffset(patch.region.left, patch.region.top)
                    drawImage(patch.image, dstOffset = at, colorFilter = filter, filterQuality = quality)
                }
            }
        }
    }
}

/** The thumbnail first, then base images, then tiles at other zooms, then the sharp tiles on top. */
private fun drawOrder(key: PageImageKey, viewZoom: Float): Int = when {
    key.isThumbnail -> -1
    key.isBase -> 0
    RenderPlanner.isSharp(key.zoom, viewZoom) -> 2
    else -> 1
}
