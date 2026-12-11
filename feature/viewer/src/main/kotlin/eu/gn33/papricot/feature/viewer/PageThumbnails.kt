// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import eu.gn33.papricot.feature.viewer.canvas.PlannedImage
import eu.gn33.papricot.feature.viewer.canvas.RenderPlan
import eu.gn33.papricot.feature.viewer.canvas.ThumbnailPlanner
import eu.gn33.papricot.feature.viewer.canvas.drawWithPictures
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.rememberKeptPictures
import eu.gn33.papricot.feature.viewer.canvas.rememberPaperPaint
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.max
import kotlin.math.roundToInt

/** Test tag of the grid of page thumbnails. */
internal const val PAGE_THUMBNAILS_TAG: String = "page_thumbnails"

/**
 * What the thumbnails show: the [document], the page the reader is on ([currentPages]; both when two are side by side),
 * and which way it reads; [onPage] goes to a page.
 */
@Stable
internal class ThumbnailsContent(
    val document: ShownDocument,
    val currentPages: () -> IntRange,
    val rightToLeft: () -> Boolean,
    val onPage: (page: Int) -> Unit,
)

/**
 * The pages of the document as a grid of thumbnails (ADR 0020), in the document's own reading direction. It opens around
 * the current page, which is marked, and follows it if the reader moves on in the document beside it.
 *
 * Every thumbnail has room for a page of A4's shape, so every row is as high as the next; other shapes are fitted into it.
 */
@Composable
internal fun PageThumbnails(content: ThumbnailsContent, contentPadding: PaddingValues, modifier: Modifier = Modifier) {
    val appDirection = LocalLayoutDirection.current
    BoxWithConstraints(modifier) {
        val width = maxWidth - contentPadding.calculateStartPadding(appDirection) - contentPadding.calculateEndPadding(appDirection)
        val columns = max(1, ((width + CELL_GAP) / (MIN_CELL_WIDTH + CELL_GAP)).toInt())
        val cell = (width - CELL_GAP * (columns - 1)) / columns
        val box = with(LocalDensity.current) {
            val paperWidth = (cell - PAPER_MARGIN * 2).roundToPx()
            IntSize(max(1, paperWidth), max(1, (paperWidth * PAPER_HEIGHT).roundToInt()))
        }
        // The row before the current page's is at the top, so there is something to see on both sides.
        val grid = rememberLazyGridState(max(0, (content.currentPages().first / columns - 1) * columns))
        RenderThumbnails(content.document, grid, box)
        FollowReader({ content.currentPages().first }, grid)
        CompositionLocalProvider(LocalLayoutDirection provides if (content.rightToLeft()) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier.testTag(PAGE_THUMBNAILS_TAG),
                state = grid,
                contentPadding = contentPadding,
                horizontalArrangement = Arrangement.spacedBy(CELL_GAP),
                verticalArrangement = Arrangement.spacedBy(ROW_GAP),
            ) {
                items(content.document.pageCount, key = { it }, contentType = { null }) { page -> PageThumbnail(page, content, box) }
            }
        }
    }
}

/** Tells the renderer which thumbnails the [grid] needs, for as long as it is there. */
@Composable
private fun RenderThumbnails(document: ShownDocument, grid: LazyGridState, box: IntSize) {
    LaunchedEffect(document, grid, box) {
        var first = grid.firstVisibleItemIndex
        var direction = 1
        try {
            snapshotFlow { grid.visiblePages to document.pageSizes }.distinctUntilChanged().collect { (visible, sizes) ->
                if (visible.first != first) direction = if (visible.first > first) 1 else -1
                first = visible.first
                document.renderer.updateThumbnails(ThumbnailPlanner.plan(visible, direction, sizes, box))
            }
        } finally {
            document.renderer.updateThumbnails(RenderPlan.EMPTY)
        }
    }
}

private val LazyGridState.visiblePages: IntRange
    get() = layoutInfo.visibleItemsInfo.let { if (it.isEmpty()) IntRange.EMPTY else it.first().index..it.last().index }

/** Keeps the page the reader is on in view, when it changes while the reader does not scroll the [grid] itself. */
@Composable
private fun FollowReader(currentPage: () -> Int, grid: LazyGridState) {
    val current by rememberUpdatedState(currentPage)
    LaunchedEffect(grid) {
        snapshotFlow { current() }.collectLatest { page ->
            val info = grid.layoutInfo
            val shown = info.visibleItemsInfo.any {
                it.index == page && it.offset.y >= 0 && it.offset.y + it.size.height <= info.viewportEndOffset - info.afterContentPadding
            }
            // Without visible items it was not laid out yet, and opens at the page anyway.
            if (!shown && info.visibleItemsInfo.isNotEmpty() && !grid.isScrollInProgress) grid.scrollToItem(page)
        }
    }
}

/** One page: its thumbnail, with a frame if the reader is on it, and its label or number below. */
@Composable
private fun PageThumbnail(page: Int, content: ThumbnailsContent, box: IntSize) {
    val document = content.document
    val image = ThumbnailPlanner.thumbnail(page, document.pageSizes[page], box)
    val isCurrent = page in content.currentPages()
    val isDamaged = page in document.renderer.damagedPages
    val description =
        if (isDamaged) stringResource(R.string.viewer_page_damaged, page + 1) else pageCaption(page, document.pageLabels)
    val paint = rememberPaperPaint()
    val renderer = document.renderer
    val pictures = rememberKeptPictures(page, document.pageSizes[page], document.contents.pictures) {
        renderer.thumbnailGeneration
        renderer.cache[image.key] != null
    }
    val colors = ThumbnailColors(
        hairline = MaterialTheme.colorScheme.outlineVariant,
        currentFrame = if (isCurrent) MaterialTheme.colorScheme.primary else null,
        paper = if (isDamaged) MaterialTheme.colorScheme.surfaceContainerHighest else paint.paper,
        filter = paint.filter,
        pageSize = document.pageSizes[page],
        pictures = pictures,
    )
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(CELL_CORNER))
            .clickable(onClickLabel = stringResource(R.string.viewer_go_to_page), role = Role.Button) { content.onPage(page) }
            .semantics {
                contentDescription = description
                selected = isCurrent
            }
            .padding(PAPER_MARGIN),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(with(LocalDensity.current) { box.height.toDp() })
                .drawBehind { drawThumbnail(image, document.renderer, colors) },
        )
        Text(
            text = thumbnailLabel(page, document.pageLabels),
            modifier = Modifier
                .padding(top = LABEL_GAP)
                .clearAndSetSemantics {},
            // The same line height for all, so the current page's row is as high as the others.
            fontWeight = if (isCurrent) FontWeight.Medium else null,
            style = MaterialTheme.typography.bodySmall,
            color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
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

/** What the document calls [page], or its number. */
private fun thumbnailLabel(page: Int, labels: PageLabels): String =
    labels.label(PageIndex(page)).ifEmpty { (page + 1).toString() }

/** Three columns on phones and in the side panels. */
private val MIN_CELL_WIDTH = 96.dp
private val CELL_GAP = 8.dp
private val ROW_GAP = 8.dp
private val CELL_CORNER = 8.dp
private val LABEL_GAP = 8.dp

/** Room around the paper for the current page's frame and the touch feedback. */
private val PAPER_MARGIN = 8.dp
private val HAIRLINE = 1.dp
private val CURRENT_FRAME = 3.dp
private val CURRENT_FRAME_GAP = 3.dp

/** A4's height for a width of 1. */
private const val PAPER_HEIGHT = 1.4143f
