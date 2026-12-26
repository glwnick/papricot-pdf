// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import eu.gn33.papricot.feature.viewer.canvas.PlannedImage
import eu.gn33.papricot.feature.viewer.canvas.ThumbnailPlanner
import eu.gn33.papricot.feature.viewer.canvas.drawWithPictures
import eu.gn33.papricot.feature.viewer.canvas.rememberKeptPictures
import eu.gn33.papricot.feature.viewer.canvas.rememberPaperPaint
import kotlin.math.max
import kotlin.math.roundToInt

/** The room for a page's picture [width] pixels wide: of A4's shape, so every row is as high as the next; others are fitted into it. */
internal fun pictureBox(width: Int): IntSize = IntSize(max(1, width), max(1, (width * PAPER_HEIGHT).roundToInt()))

/** A small picture of [page] of [document] as large as fits [box], in the reading colors, with a [frame] around it if it has a color. */
@Composable
internal fun PagePicture(page: Int, document: ShownDocument, box: IntSize, frame: Color?, modifier: Modifier = Modifier) {
    val size = document.pageSizes[page]
    val image = ThumbnailPlanner.thumbnail(page, size, box)
    val isDamaged = page in document.renderer.damagedPages
    val paint = rememberPaperPaint()
    val renderer = document.renderer
    val pictures = rememberKeptPictures(page, size, document.contents.pictures) {
        renderer.thumbnailGeneration
        renderer.cache[image.key] != null
    }
    val colors = ThumbnailColors(
        hairline = MaterialTheme.colorScheme.outlineVariant,
        currentFrame = frame,
        paper = if (isDamaged) MaterialTheme.colorScheme.surfaceContainerHighest else paint.paper,
        filter = paint.filter,
        pageSize = size,
        pictures = pictures,
    )
    Spacer(
        modifier
            .height(with(LocalDensity.current) { box.height.toDp() })
            .drawBehind { drawThumbnail(image, renderer, colors) },
    )
}

/**
 * The colors of a thumbnail; in a reading mode its [paper], the [filter] and the [pictures] that keep their own colors,
 * null until they are known (ADR 0025).
 */
private class ThumbnailColors(
    val hairline: Color,
    val currentFrame: Color?,
    val paper: Color,
    val filter: ColorFilter?,
    val pageSize: PageSize,
    val pictures: List<Rect>?,
)

/**
 * The [image] on its paper in the middle, with a hairline around it and nothing over it (docs/design.md section 3.3). The
 * current page's frame keeps a gap to the paper: the dark theme's light primary does not stand out from white.
 */
private fun DrawScope.drawThumbnail(image: PlannedImage, renderer: PageRenderer<ImageBitmap>, colors: ThumbnailColors) {
    // Subscribes the drawing to new thumbnails.
    renderer.thumbnailGeneration
    val region = image.request.region
    val left = (size.width.roundToInt() - region.width) / 2
    val top = (size.height.roundToInt() - region.height) / 2
    val hairline = HAIRLINE.toPx()
    drawRect(
        colors.hairline,
        topLeft = Offset(left - hairline, top - hairline),
        size = Size(region.width + 2 * hairline, region.height + 2 * hairline),
    )
    if (colors.currentFrame != null) {
        val width = CURRENT_FRAME.toPx()
        // A stroke is drawn around the middle of its line.
        val reach = CURRENT_FRAME_GAP.toPx() + width / 2
        drawRect(
            colors.currentFrame,
            topLeft = Offset(left - reach, top - reach),
            size = Size(region.width + 2 * reach, region.height + 2 * reach),
            style = Stroke(width),
        )
    }
    val rendered = renderer.cache[image.key]
    // In a reading mode, paper until the pictures are known too, so a photo never shows turned over for a moment.
    if (rendered == null || colors.pictures == null) {
        drawRect(colors.paper, Offset(left.toFloat(), top.toFloat()), Size(region.width.toFloat(), region.height.toFloat()))
    } else {
        // Rendered at this very size.
        val area = IntRect(left, top, left + rendered.width, top + rendered.height)
        drawWithPictures(rendered, area, colors.pageSize, colors.filter, colors.pictures)
    }
}

private val HAIRLINE = 1.dp
private val CURRENT_FRAME = 3.dp
private val CURRENT_FRAME_GAP = 3.dp

/** A4's height for a width of 1. */
private const val PAPER_HEIGHT = 1.4143f
