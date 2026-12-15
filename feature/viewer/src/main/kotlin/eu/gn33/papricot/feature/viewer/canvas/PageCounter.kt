// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.util.LruCache
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.feature.viewer.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Test tag of the page counter beside the page scroller's thumb. */
const val PAGE_COUNTER_TAG: String = "page_counter"

/**
 * Beside the page scroller's thumb while it shows and is not dragged: the current page and the number of pages,
 * "12 / 340", or with the document's own label, "iv (4 / 20)" (docs/adr/0034-page-counter.md).
 *
 * TalkBack does not read it: the scroller it belongs to already says the same as its value ("Page 12 of 340").
 * Its pill is drawn from a hardware bitmap of a disc and a plain rectangle, as the thumb's is, so it needs no GPU
 * program of its own on the first frame of a document (ADR 0013); a disc not made yet is made on a background thread,
 * and the counter shows once it is there, a frame or so later.
 */
@Composable
internal fun PageCounter(page: Int, labels: PageLabels, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    // The direction of the first letters, else left to right: "4 / 1000" in every language, as a number with a slash is
    // read, rather than "1000 / 4" in a right-to-left layout; a label or a translation with words takes their direction.
    val style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = TABULAR_FIGURES, textDirection = TextDirection.ContentOrLtr)
    val density = LocalDensity.current
    val height = with(density) { (style.lineHeight.toPx() + 2 * COUNTER_VERTICAL_PADDING.toPx()).roundToInt() }
    val key = DiscKey(height, color)
    var disc by remember(key) { mutableStateOf(discs[key]) }
    if (disc == null) {
        LaunchedEffect(key) {
            disc = withContext(Dispatchers.Default) { makeDisc(height, color) }.also { discs.put(key, it) }
        }
    }
    val heightDp = with(density) { height.toDp() }
    Box(
        modifier
            .testTag(PAGE_COUNTER_TAG)
            .height(heightDp)
            .widthIn(min = heightDp)
            .drawBehind {
                val image = disc ?: return@drawBehind
                val pieces = PillPieces.of(size.width.roundToInt(), image.height)
                // Pixel for pixel, so without filtering; the halves of the disc are the pill's ends.
                drawImage(
                    image,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(pieces.startWidth, image.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(pieces.startWidth, image.height),
                    filterQuality = FilterQuality.None,
                )
                if (pieces.middleWidth > 0) {
                    drawRect(color, Offset(pieces.middleStart.toFloat(), 0f), Size(pieces.middleWidth.toFloat(), image.height.toFloat()))
                }
                drawImage(
                    image,
                    srcOffset = IntOffset(pieces.startWidth, 0),
                    srcSize = IntSize(image.width - pieces.startWidth, image.height),
                    dstOffset = IntOffset(pieces.endStart, 0),
                    dstSize = IntSize(image.width - pieces.startWidth, image.height),
                    filterQuality = FilterQuality.None,
                )
            }
            .padding(horizontal = COUNTER_HORIZONTAL_PADDING),
        contentAlignment = Alignment.Center,
    ) {
        if (disc != null) {
            Text(
                text = pageCounterText(page, labels),
                // Hidden where its text is: hiding the box would leave the text in the tree (found by PageNavigationTest).
                modifier = Modifier.semantics { hideFromAccessibility() },
                style = style,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** "12 / 340" for [page] (an index), or "iv (4 / 20)" where the document labels it other than by its number. */
@Composable
@ReadOnlyComposable
internal fun pageCounterText(page: Int, labels: PageLabels): String {
    val number = page + 1
    val label = ownLabel(page, labels)
    return if (label == null) {
        stringResource(R.string.viewer_page_counter, number, labels.pageCount)
    } else {
        // Not wrapped for the layout's direction, as captions are: the label leads, so it gives the counter its direction.
        stringResource(R.string.viewer_page_label_counter, label, number, labels.pageCount)
    }
}

/**
 * Where the parts of a pill [width] pixels wide are drawn from a disc [diameter] pixels across: its first half at the
 * start, a rectangle in the middle and its other half at the end, meeting on whole pixels. A pill narrower than the disc
 * is drawn as wide as the disc.
 */
internal data class PillPieces(val startWidth: Int, val middleStart: Int, val middleWidth: Int, val endStart: Int) {
    companion object {
        fun of(width: Int, diameter: Int): PillPieces {
            val start = diameter / 2
            val end = diameter - start
            val middle = maxOf(0, width - diameter)
            return PillPieces(startWidth = start, middleStart = start, middleWidth = middle, endStart = start + middle).also {
                check(it.endStart + end == maxOf(width, diameter))
            }
        }
    }
}

/**
 * The top of an item [itemHeight] pixels high beside the thumb at [thumbTop], [thumbHeight] pixels high: centered on the
 * thumb, and kept inside the track, [trackHeight] pixels high.
 */
internal fun besideThumb(thumbTop: Int, thumbHeight: Int, itemHeight: Int, trackHeight: Int): Int =
    (thumbTop + thumbHeight / 2 - itemHeight / 2).coerceIn(0, maxOf(0, trackHeight - itemHeight))

private fun makeDisc(diameter: Int, color: Color): ImageBitmap {
    val bitmap = createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888)
    val radius = diameter / 2f
    Canvas(bitmap).drawCircle(radius, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color.toArgb() })
    val hardware = bitmap.copy(Bitmap.Config.HARDWARE, false) ?: return bitmap.also { it.prepareToDraw() }.asImageBitmap()
    bitmap.recycle()
    return hardware.asImageBitmap()
}

private data class DiscKey(val diameter: Int, val color: Color)

/** Discs made so far, used only on the main thread: one per theme and font size, a few kilobytes each. */
private val discs = LruCache<DiscKey, ImageBitmap>(MAX_DISCS)

private const val MAX_DISCS = 8

/** Figures of one width, so the counter keeps its width from page to page while it follows the thumb. */
private const val TABULAR_FIGURES = "tnum"

private val COUNTER_HORIZONTAL_PADDING = 8.dp
private val COUNTER_VERTICAL_PADDING = 4.dp

/** Between the counter and the thumb's pill. */
internal val COUNTER_GAP = 8.dp
