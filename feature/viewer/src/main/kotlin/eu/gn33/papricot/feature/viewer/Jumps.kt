// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.ui.ExternalLinkDialog
import eu.gn33.papricot.feature.viewer.canvas.CanvasLinks
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PageLinksSource
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import eu.gn33.papricot.feature.viewer.canvas.PageView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Jumps of [canvas] to a page ([onJump] runs first), each named in system traces from the request until the [renderer] has drawn the view
 * with that page ([TRACE_GO_TO_PAGE]), which the go-to-page benchmark measures.
 */
@Composable
internal fun rememberJumps(
    canvas: DocumentCanvasState,
    renderer: PageRenderer<ImageBitmap>,
    onJump: () -> Unit
): (page: Int, view: PageView) -> Unit {
    var jump by remember(canvas) { mutableStateOf<Jump?>(null) }
    LaunchedEffect(jump) {
        val current = jump ?: return@LaunchedEffect
        try {
            snapshotFlow {
                renderer.generation
                current.page in renderer.damagedPages ||
                    renderer.isViewComplete && renderer.cache.keysOf(current.page).any { it.isBase }
            }.first { it }
        } finally {
            // Also when a newer jump replaces this one, or the viewer is left first.
            OpenTrace.end(TRACE_GO_TO_PAGE, current.cookie)
        }
    }
    return { page, view ->
        onJump()
        val cookie = OpenTrace.begin(TRACE_GO_TO_PAGE)
        canvas.goTo(page, view)
        jump = Jump(page, cookie)
    }
}

private class Jump(val page: Int, val cookie: Int)

/**
 * Follows links on pages and entries of the table of contents: to a place in the document at once, and outside it only
 * once the reader has seen the [address] and said so ([ExternalLinkDialog]).
 */
@Stable
internal class LinkFollower(
    val wayBack: WayBack,
    asked: MutableState<String?>,
    private val canvas: DocumentCanvasState,
    private val goTo: (page: Int, view: PageView) -> Unit,
) {
    /** The address the reader is asked about, if any. */
    var address: String? by asked
        private set

    /** With [keepPlace], the reader can come back to where they are now. */
    fun follow(target: LinkTarget, keepPlace: Boolean) {
        when (target) {
            is LinkTarget.External -> address = target.uri
            is LinkTarget.Page -> {
                if (keepPlace) wayBack.leave(canvas)
                goTo(target.page.value, target.point?.let(PageView::At) ?: PageView.Top)
            }
        }
    }

    fun forgetAddress() {
        address = null
    }
}

@Composable
internal fun rememberLinkFollower(
    document: ShownDocument,
    canvas: DocumentCanvasState,
    goTo: (page: Int, view: PageView) -> Unit,
): LinkFollower {
    val wayBack = rememberWayBack(document)
    val asked = rememberSaveable(document) { mutableStateOf<String?>(null) }
    val currentGoTo by rememberUpdatedState(goTo)
    return remember(wayBack, asked, canvas) { LinkFollower(wayBack, asked, canvas) { page, view -> currentGoTo(page, view) } }
}

/** Trace section from asking for a page to the view with it drawn (ADR 0014). */
internal const val TRACE_GO_TO_PAGE = "Papricot.goToPage"

/** Asks before an address [links] follows opens outside the app (ADR 0021), telling what happened through [messages]. */
@Composable
internal fun LinkAddressDialog(links: LinkFollower, messages: SnackbarHostState) {
    val scope = rememberCoroutineScope()
    links.address?.let { address ->
        ExternalLinkDialog(address, onMessage = { scope.launch { messages.showSnackbar(it) } }, onClose = links::forgetAddress)
    }
}

/** The links of the pages of [document], a tap on which [follower] follows. */
@Composable
internal fun rememberCanvasLinks(document: ShownDocument, follower: LinkFollower): CanvasLinks {
    val links = document.contents.links
    val version = document.changes.linksVersion
    val source = remember(links, version) { LinksAtVersion(links, version) }
    return remember(source, follower) { CanvasLinks(source) { follower.follow(it, keepPlace = true) } }
}

/** The links of [source] once they changed [version] times: another source each time, so those read before are read anew. */
private class LinksAtVersion(source: PageLinksSource, val version: Int) : PageLinksSource by source
