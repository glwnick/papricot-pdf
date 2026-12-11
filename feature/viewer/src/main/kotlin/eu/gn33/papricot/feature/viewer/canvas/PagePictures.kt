// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.IntRect
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The colors of the reading mode the pages are drawn in; null for the document's own colors. */
internal val LocalPageColors = staticCompositionLocalOf<PageColors?> { null }

/** Paper and the filter images go through, for small images of pages such as thumbnails. */
@Immutable
internal class PaperPaint(val paper: Color, val filter: ColorFilter?)

/** The [PaperPaint] of the reading mode in [LocalPageColors]: white paper and no filter for the document's own colors. */
@Composable
internal fun rememberPaperPaint(): PaperPaint {
    val colors = LocalPageColors.current
    return remember(colors) {
        if (colors == null) {
            PaperPaint(
                Color.White,
                null
            )
        } else {
            PaperPaint(Color(colors.paper), ColorFilter.colorMatrix(ColorMatrix(colors.matrix())))
        }
    }
}

/** Where a page shows pictures, in points, or null if that cannot be read (ADR 0025). */
fun interface PagePicturesSource {
    suspend fun picturesOf(page: Int): List<Rect>?
}

/**
 * The pictures of [session]'s pages, kept for as many as a screen of thumbnails shows, so a page that comes back on screen,
 * or that was seen as a thumbnail, has them at once.
 */
class SessionPictures(session: DocumentSession, scope: CoroutineScope) : PagePicturesSource {
    private val pages = RecentPages(scope, KEPT_PAGES) { session.areas(it, PageAreaKind.Pictures) }

    override suspend fun picturesOf(page: Int): List<Rect>? = pages.of(page)
}

/**
 * How pages are drawn in a reading mode: in [colors], through their color matrix ([filter]), with the [pictures] of the
 * pages on screen in their own colors.
 */
@Stable
internal class PagePaint(val colors: PageColors, val filter: ColorFilter, private val pictures: Map<Int, List<Rect>>) {
    /** The pictures of [page] that keep their colors; null until they are read. A page that cannot be read has none. */
    fun keptOn(page: Int, size: PageSize): List<Rect>? = pictures[page]?.let { colors.keptAsTheyAre(it, size) }
}

/**
 * The paint of the pages in [colors] (none for the document's own colors), with the pictures of the [visiblePages] read
 * from [source] as soon as they come on screen: a page waits for them before it shows its images, so a photo never shows
 * turned over for a moment. They stay read while the reader changes from one reading mode to another.
 */
@Composable
internal fun rememberPagePaint(colors: PageColors?, source: PagePicturesSource?, visiblePages: State<List<Int>>): PagePaint? {
    val pictures = remember(source) { mutableStateMapOf<Int, List<Rect>>() }
    val isOn = colors != null
    LaunchedEffect(pictures, isOn) {
        if (!isOn) {
            pictures.clear()
            return@LaunchedEffect
        }
        snapshotFlow { visiblePages.value }.collectLatest { pages ->
            pictures.keys.retainAll(pages)
            coroutineScope {
                for (page in pages) {
                    if (page in pictures) continue
                    launch { pictures[page] = source?.picturesOf(page).orEmpty() }
                }
            }
        }
    }
    return remember(colors, pictures) { colors?.let { PagePaint(it, ColorFilter.colorMatrix(ColorMatrix(it.matrix())), pictures) } }
}

/**
 * In the reading mode in [LocalPageColors], the pictures of [page] (of [size]) that keep their colors on a small image of
 * it, such as a thumbnail: read from [source] once [isDrawn] says the image is there, so they never come before it, and
 * null until then. Empty in the document's own colors, or without a [source].
 */
@Composable
internal fun rememberKeptPictures(page: Int, size: PageSize, source: PagePicturesSource?, isDrawn: () -> Boolean): List<Rect>? {
    val colors = LocalPageColors.current
    var pictures by remember(source, page) { mutableStateOf<List<Rect>?>(null) }
    val isOn = colors != null
    LaunchedEffect(source, page, isOn) {
        if (!isOn || source == null || pictures != null) return@LaunchedEffect
        val _ = snapshotFlow { isDrawn() }.first { it }
        pictures = source.picturesOf(page).orEmpty()
    }
    return if (colors == null || source == null) emptyList() else pictures?.let { colors.keptAsTheyAre(it, size) }
}

/**
 * Draws [image] of a page of [pageSize] over [area] through [filter], then again as it is over each of the page's
 * [pictures] (in points), the image's pixels each of them covers. An image of that very size is not filtered.
 */
internal fun DrawScope.drawWithPictures(image: ImageBitmap, area: IntRect, pageSize: PageSize, filter: ColorFilter?, pictures: List<Rect>) {
    val quality = if (image.width == area.width && image.height == area.height) FilterQuality.None else FilterQuality.Low
    drawImage(image, dstOffset = area.topLeft, dstSize = area.size, colorFilter = filter, filterQuality = quality)
    if (filter == null) return
    val scale = area.width / pageSize.width
    for (picture in pictures) {
        val cover = picture.coverAt(scale).translate(area.topLeft)
        if (cover.isEmpty) continue
        clipRect(cover.left.toFloat(), cover.top.toFloat(), cover.right.toFloat(), cover.bottom.toFloat()) {
            drawImage(image, dstOffset = area.topLeft, dstSize = area.size, filterQuality = quality)
        }
    }
}

/** Thumbnails a screen can show, with room to spare (ADR 0020). */
private const val KEPT_PAGES = 64
