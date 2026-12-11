// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.ui.ExternalAddress
import eu.gn33.papricot.feature.viewer.R
import kotlinx.coroutines.CancellationException

/** The links of a page; none if they cannot be read. */
fun interface PageLinksSource {
    suspend fun linksOf(page: Int): List<Link>
}

/** The links on the pages of the canvas, and what following one does. */
class CanvasLinks(val source: PageLinksSource, val onLink: (LinkTarget) -> Unit)

/** Links of [session]'s pages (ADR 0021). */
internal class SessionLinks(private val session: DocumentSession) : PageLinksSource {
    /** None where the page cannot be read: damaged, the engine gone (the renderer reports it), or closed meanwhile. */
    override suspend fun linksOf(page: Int): List<Link> = try {
        session.links(PageIndex(page))
    } catch (e: CancellationException) {
        throw e
    } catch (expected: DocumentDamagedException) {
        emptyList()
    } catch (expected: EngineDiedException) {
        emptyList()
    } catch (expected: IllegalStateException) {
        emptyList()
    }
}

/** [link] on [page]. */
internal data class PlacedLink(val page: Int, val link: Link)

/** The links of the pages on screen, as they are read, and which of them has the keyboard's focus. */
@Stable
internal class LinksOnScreen(
    private val canvas: DocumentCanvasState,
    private val touches: TouchRecord,
    private val tap: () -> CanvasTap?,
    private val onLink: (LinkTarget) -> Unit,
) {
    val ofPages = mutableStateMapOf<Int, List<Link>>()

    private var focused: PlacedLink? by mutableStateOf(null)

    /** Whether the link with focus can no longer be seen. */
    val isFocusOutOfView: Boolean get() = focused?.let { !canvas.shows(it.page, it.link.bounds) } == true

    fun follow(placed: PlacedLink) {
        val tap = tap()
        when {
            !touches.isTouching -> onLink(placed.link.target)
            // A touch that stops a fling is not a tap on what happens to be under it.
            touches.stoppedMotion -> Unit
            tap != null && tap.isBefore(placed) -> tap.action()
            else -> onLink(placed.link.target)
        }
    }

    private fun CanvasTap.isBefore(placed: PlacedLink): Boolean = when (before) {
        CanvasTap.Links.None -> false
        CanvasTap.Links.Large -> canvas.coverOf(placed.page, placed.link.bounds) > MOST
        CanvasTap.Links.All -> true
    }

    /** With focus, [placed] comes into view with [room] pixels around it. */
    fun onFocusChange(placed: PlacedLink, isFocused: Boolean, room: Float) {
        if (isFocused) {
            focused = placed
            canvas.bringIntoView(placed.page, placed.link.bounds, room)
        } else if (focused == placed) {
            focused = null
        }
    }

    private companion object {
        const val MOST = 0.5f
    }
}

/**
 * Reads the links of the visible pages once the view is drawn and has stayed the same for a moment, so they never compete
 * with rendering or cost a fling anything. When a link with keyboard focus leaves the view, the canvas takes the [focus], so
 * Enter follows no link the reader does not see. [tap] is what a tap on the canvas does.
 */
@Composable
internal fun rememberPageLinks(
    links: CanvasLinks?,
    renderer: PageRenderer<ImageBitmap>,
    canvas: DocumentCanvasState,
    visiblePages: State<List<Int>>,
    tap: CanvasTap?,
    touches: TouchRecord,
    focus: FocusRequester,
): LinksOnScreen {
    val currentOnLink by rememberUpdatedState(links?.onLink)
    val currentTap by rememberUpdatedState(tap)
    val onScreen = remember(links?.source, canvas, touches) {
        LinksOnScreen(canvas, touches, { currentTap }) { currentOnLink?.invoke(it) }
    }
    LaunchedEffect(onScreen, renderer) {
        val source = links?.source ?: return@LaunchedEffect
        whenSettled(renderer, visiblePages) { pages ->
            onScreen.ofPages.keys.retainAll(pages)
            for (page in pages) if (page !in onScreen.ofPages) onScreen.ofPages[page] = source.linksOf(page).take(MAX_LINKS)
        }
    }
    LaunchedEffect(onScreen, focus) {
        snapshotFlow { onScreen.isFocusOutOfView }.collect { if (it) focus.requestFocus() }
    }
    return onScreen
}

/**
 * The links of [page], each where the page shows it ([geometry]), to touch, to reach with the keyboard, and for TalkBack,
 * which reads each at its place in the page's text ([order], from the middle of the link on the page). They draw nothing
 * but the touch and the focus on them: how a link looks is up to the document.
 */
@Composable
internal fun PageLinks(page: Int, onScreen: LinksOnScreen, labels: PageLabels, geometry: () -> PageGeometry, order: (Point) -> Float) {
    val links = onScreen.ofPages[page].orEmpty()
    if (links.isEmpty()) return
    // Scrolling moves the page with its links, whose places on it stay the same: only when those change are they laid out.
    val areas by remember(links, geometry) { derivedStateOf { geometry().let { current -> links.map { current.areaOf(it.bounds) } } } }
    Layout(
        content = {
            for (link in links) LinkArea(PlacedLink(page, link), onScreen, labels, order(link.bounds.middle))
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val placeables = measurables.zip(areas) { link, area -> link.measure(Constraints.fixed(area.width, area.height)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            for ((link, area) in placeables.zip(areas)) if (!area.isEmpty) link.place(area.left, area.top)
        }
    }
}

@Composable
private fun LinkArea(placed: PlacedLink, onScreen: LinksOnScreen, labels: PageLabels, traversal: Float) {
    val description = when (val target = placed.link.target) {
        is LinkTarget.Page -> stringResource(R.string.viewer_link_to_page, pageName(target.page.value, labels))
        is LinkTarget.External -> stringResource(
            R.string.viewer_link_to_address,
            remember(target) { ExternalAddress.of(target.uri).text },
        )
    }
    val ring = onPaperColor()
    var focused by remember { mutableStateOf(false) }
    val room = with(LocalDensity.current) { FOCUS_ROOM.toPx() }
    Box(
        Modifier
            .semantics {
                contentDescription = description
                traversalIndex = traversal
            }
            .onFocusChanged {
                focused = it.isFocused
                onScreen.onFocusChange(placed, it.isFocused, room)
            }
            .drawWithContent {
                drawContent()
                if (focused) drawRing(ring)
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(role = Role.Button) { onScreen.follow(placed) },
    )
}

private val Rect.middle: Point get() = Point((left + right) / 2, (top + bottom) / 2)

/** Around the area, clear of the text in it. */
private fun DrawScope.drawRing(color: Color) {
    val width = FOCUS_RING_WIDTH.toPx()
    val out = FOCUS_RING_OUTSET.toPx()
    drawRect(color, Offset(-out, -out), Size(size.width + 2 * out, size.height + 2 * out), style = Stroke(width))
}

/** More than a page a person reads has. */
private const val MAX_LINKS = 500
private val FOCUS_RING_WIDTH = 2.dp

/** From the link to the middle of the ring. */
private val FOCUS_RING_OUTSET = 3.dp

/** Around a link that comes into view, for its ring and a little more. */
private val FOCUS_ROOM = 8.dp
