// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.model.PageLabels
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Test tag of the page scroller's thumb. */
const val PAGE_SCROLLER_TAG: String = "page_scroller"

/**
 * The page scroller (ADR 0014): a thumb on the end edge of the canvas that shows how far through the document the
 * reader is. Dragged, it shows the page it points at, with a preview and its [PageLabels] caption, and goes there when
 * let go ([onGoTo]); the document does not move while dragging, so nothing is rendered for the pages passed on the way.
 *
 * It shows with the viewer's bars ([shown]), and while the document moves and for a moment after, so it can be grabbed
 * mid-fling, with the [PageCounter] beside the thumb while it is not dragged; it keeps to the space between [topInset]
 * and [bottomInset], below and above the bars. TalkBack sees an adjustable control named [label] whose value is the
 * current page: swiping up or down turns one page, or as many as it takes to change the current one where several are
 * on screen.
 */
@Composable
fun PageScroller(
    state: DocumentCanvasState,
    labels: PageLabels,
    previews: PagePreviews<ImageBitmap>,
    shown: Boolean,
    label: String,
    onGoTo: (page: Int) -> Unit,
    modifier: Modifier = Modifier,
    pictures: PagePicturesSource? = null,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
) {
    if (labels.pageCount < 2 || !state.canScroll) return
    // The progress the thumb was dragged to, or null when it is not being dragged.
    var dragged by remember(state) { mutableStateOf<Float?>(null) }
    var moving by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        snapshotFlow { state.scrollOffset }.drop(1).collectLatest {
            moving = true
            delay(SHOW_AFTER_MOVING_MS)
            moving = false
        }
    }
    AnimatedVisibility(
        visible = shown || moving || dragged != null,
        modifier = modifier
            .fillMaxSize()
            .padding(top = topInset + TRACK_PADDING, bottom = bottomInset + TRACK_PADDING),
        enter = fadeIn(tween(FADE_MS)),
        exit = fadeOut(tween(FADE_MS)),
    ) {
        Track(
            state = state,
            labels = labels,
            previews = remember(previews, pictures) { Previews(previews, pictures) },
            label = label,
            dragged = dragged,
            onDrag = { dragged = it },
            onRelease = { page ->
                dragged = null
                previews.stop()
                if (page != null && page != state.currentPage) onGoTo(page)
            },
            onGoTo = onGoTo,
        )
    }
}

/** The thumb, placed by the progress, and the bubble beside it while it is dragged. */
@Composable
private fun Track(
    state: DocumentCanvasState,
    labels: PageLabels,
    previews: Previews,
    label: String,
    dragged: Float?,
    onDrag: (Float) -> Unit,
    onRelease: (page: Int?) -> Unit,
    onGoTo: (page: Int) -> Unit,
) {
    val span = remember { TrackSpan() }
    Layout(
        content = {
            Thumb(state, labels, label, dragged, span, onDrag, onRelease, onGoTo)
            // Dragged, the bubble takes the counter's place: it names the page the thumb points at.
            if (dragged != null) Bubble(state.pageAtProgress(dragged), state, labels, previews) else PageCounter(state.currentPage, labels)
        },
    ) { measurables, constraints ->
        val thumb = measurables[0].measure(Constraints.fixed(THUMB_TOUCH_WIDTH.roundToPx(), THUMB_TOUCH_HEIGHT.roundToPx()))
        // The bubble keeps clear of the finger on the thumb; the counter sits right beside the pill.
        val besideEnd = if (dragged != null) {
            thumb.width + BUBBLE_GAP.roundToPx()
        } else {
            (PILL_END_MARGIN + PILL_WIDTH + COUNTER_GAP).roundToPx()
        }
        val item = measurables[1].measure(Constraints(maxWidth = max(0, constraints.maxWidth - besideEnd - BUBBLE_GAP.roundToPx())))
        val height = constraints.maxHeight
        span.pixels = max(1, height - thumb.height)
        val thumbY = ((dragged ?: state.progress) * span.pixels).roundToInt()
        layout(constraints.maxWidth, height) {
            // Placed relative to the start, so in right-to-left layouts the thumb is on the left edge, the end.
            thumb.placeRelative(constraints.maxWidth - thumb.width, thumbY)
            item.placeRelative(constraints.maxWidth - besideEnd - item.width, besideThumb(thumbY, thumb.height, item.height, height))
        }
    }
}

/** How far the thumb can travel, in pixels, from the latest layout; read by the drag gesture. */
private class TrackSpan {
    var pixels: Int = 1
}

@Composable
private fun Thumb(
    state: DocumentCanvasState,
    labels: PageLabels,
    label: String,
    dragged: Float?,
    span: TrackSpan,
    onDrag: (Float) -> Unit,
    onRelease: (page: Int?) -> Unit,
    onGoTo: (page: Int) -> Unit,
) {
    val density = LocalDensity.current
    val color = if (dragged != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    val pill = rememberPill(with(density) { IntSize(PILL_WIDTH.roundToPx(), PILL_HEIGHT.roundToPx()) }, color)
    val endMargin = with(density) { PILL_END_MARGIN.roundToPx() }
    val current = state.currentPage
    val caption = pageCaption(current, labels)
    val lastPage = labels.pageCount - 1
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnRelease by rememberUpdatedState(onRelease)
    Box(
        Modifier
            .testTag(PAGE_SCROLLER_TAG)
            .coversInk()
            // Android's back gesture starts at the screen edges; the thumb keeps its own drags.
            .systemGestureExclusion()
            .semantics {
                contentDescription = label
                stateDescription = caption
                progressBarRangeInfo = ProgressBarRangeInfo(current.toFloat(), 0f..lastPage.toFloat(), steps = max(0, lastPage - 1))
                setProgress { value ->
                    val page = state.pageToTurnTo(value.roundToInt().coerceIn(0, lastPage))
                    if (page != current) onGoTo(page)
                    true
                }
            }
            .pointerInput(state) {
                // Kept here rather than read back from the state, which only changes once the screen recomposes.
                var progress = 0f
                detectVerticalDragGestures(
                    onDragStart = {
                        progress = state.progress
                        currentOnDrag(progress)
                    },
                    onDragEnd = { currentOnRelease(state.pageAtProgress(progress)) },
                    onDragCancel = { currentOnRelease(null) },
                ) { change, dy ->
                    change.consume()
                    progress = (progress + dy / span.pixels).coerceIn(0f, 1f)
                    currentOnDrag(progress)
                }
            }
            .drawBehind {
                val x = if (layoutDirection == LayoutDirection.Ltr) size.width - endMargin - pill.width else endMargin.toFloat()
                drawImage(
                    pill,
                    dstOffset = IntOffset(x.roundToInt(), ((size.height - pill.height) / 2).roundToInt()),
                    dstSize = IntSize(pill.width, pill.height),
                    filterQuality = FilterQuality.None,
                )
            },
    )
}

/** The previews of pages the bubble shows, and where their [pictures] are for a reading mode. */
@Immutable
private class Previews(val images: PagePreviews<ImageBitmap>, val pictures: PagePicturesSource?)

/** Beside the thumb while it is dragged: a preview of [page] and its caption. */
@Composable
private fun Bubble(page: Int, state: DocumentCanvasState, labels: PageLabels, previews: Previews) {
    val density = LocalDensity.current
    val pageSize = state.layout?.size(page)
    // The page's shape, as wide as the preview allows, or less for a tall page.
    val scale = if (pageSize == null) 1f else min(PREVIEW_MAX_WIDTH.value / pageSize.width, PREVIEW_MAX_HEIGHT.value / pageSize.height)
    val width = if (pageSize == null) PREVIEW_MAX_WIDTH else (pageSize.width * scale).dp
    val height = if (pageSize == null) PREVIEW_MAX_WIDTH else (pageSize.height * scale).dp
    val pixels = with(density) { IntSize(width.roundToPx(), height.roundToPx()) }
    LaunchedEffect(page, pixels) { previews.images.request(page, pixels.width, pixels.height) }
    val paint = rememberPaperPaint()
    val pictures = if (pageSize == null) {
        null
    } else {
        rememberKeptPictures(page, pageSize, previews.pictures) { previews.images[page, pixels.width, pixels.height] != null }
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(modifier = Modifier.padding(BUBBLE_PADDING), horizontalAlignment = Alignment.CenterHorizontally) {
            // Paper, which fills in once the preview arrives (docs/design.md section 7).
            Box(
                Modifier
                    .size(width, height)
                    .drawBehind {
                        val image = previews.images[page, pixels.width, pixels.height]
                        // In a reading mode, paper until the pictures are known too (ADR 0025).
                        if (image == null || pageSize == null || pictures == null) {
                            drawRect(paint.paper)
                        } else {
                            val area = IntRect(0, 0, size.width.roundToInt(), size.height.roundToInt())
                            drawWithPictures(image, area, pageSize, paint.filter, pictures)
                        }
                    },
            )
            Text(
                text = pageCaption(page, labels),
                modifier = Modifier.padding(top = BUBBLE_PADDING),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * A pill of [size] pixels in [color], as a hardware bitmap: drawn like the pages, it needs no GPU program of its own on
 * the first frame of a document, which the bars and the scroller share (ADR 0013). Pills are kept for the process, as
 * icons are, so opening another document makes none (on Android 9, making one delayed the first frame).
 */
@Composable
private fun rememberPill(size: IntSize, color: Color): ImageBitmap = remember(size, color) {
    val key = PillKey(size, color)
    pills[key] ?: makePill(size, color).also { pills.put(key, it) }
}

private fun makePill(size: IntSize, color: Color): ImageBitmap {
    val bitmap = createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    val radius = size.width / 2f
    Canvas(bitmap).drawRoundRect(
        RectF(0f, 0f, size.width.toFloat(), size.height.toFloat()),
        radius,
        radius,
        Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toArgb() },
    )
    val hardware = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: return bitmap.also { it.prepareToDraw() }.asImageBitmap()
    bitmap.recycle()
    return hardware.asImageBitmap()
}

private data class PillKey(val size: IntSize, val color: Color)

/** Pills made so far, used only on the main thread: at rest and dragged, in both themes, a few kilobytes each. */
private val pills = LruCache<PillKey, ImageBitmap>(MAX_PILLS)

private const val MAX_PILLS = 8

/** How long the scroller stays after the document stopped moving, so it can still be grabbed. */
private const val SHOW_AFTER_MOVING_MS = 1500L

/** Short duration from docs/design.md section 6. */
private const val FADE_MS = 150

private val PILL_WIDTH = 8.dp
private val PILL_HEIGHT = 48.dp

/** The pill sits inside the page margin (16 dp on phones), clear of the screen edge. */
private val PILL_END_MARGIN = 4.dp

/** The thumb's touch target: 48 dp wide from the edge (docs/design.md section 9), and the pill's height plus 8 dp. */
private val THUMB_TOUCH_WIDTH = 48.dp
private val THUMB_TOUCH_HEIGHT = 56.dp

/**
 * Space at both ends of the track: with the thumb's own 4 dp around the pill, the pill's top lines up with the first
 * page's top at the start of the document (16 dp below the bars on phones).
 */
private val TRACK_PADDING = 12.dp

private val BUBBLE_GAP = 8.dp
private val BUBBLE_PADDING = 8.dp
private val PREVIEW_MAX_WIDTH = 96.dp
private val PREVIEW_MAX_HEIGHT = 136.dp
