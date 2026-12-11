// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import kotlinx.coroutines.flow.first

/** Where a side panel shows, by window width (docs/design.md section 2.2). */
internal enum class PanelPlace {
    /** A bottom sheet over the document. */
    Sheet,

    /** A side sheet over the document. */
    Over,

    /** A panel beside the document, which stays while reading. */
    Beside,
    ;

    companion object {
        val current: PanelPlace
            @Composable @ReadOnlyComposable
            get() {
                val width = LocalWindowInfo.current.containerDpSize.width
                return if (width < MEDIUM_WIDTH) Sheet else if (width < EXPANDED_WIDTH) Over else Beside
            }

        private val MEDIUM_WIDTH = 600.dp
        private val EXPANDED_WIDTH = 840.dp
    }
}

/**
 * Something to find one's way in the document with: its thumbnails or its table of contents. [body] gets the room to leave
 * at its bottom, and what to call before it goes somewhere, which closes the panel where it is over the document.
 */
@Stable
internal class SidePanel(@StringRes val title: Int, val body: @Composable (bottom: Dp, onLeave: () -> Unit) -> Unit)

/** The page thumbnails of [document] as [canvas] shows it; choosing one calls [onPage]. */
@Composable
internal fun rememberThumbnails(document: ShownDocument, canvas: DocumentCanvasState, onPage: (page: Int) -> Unit): SidePanel {
    val currentOnPage by rememberUpdatedState(onPage)
    return remember(document, canvas) {
        SidePanel(R.string.viewer_thumbnails) { bottom, onLeave ->
            val currentOnLeave by rememberUpdatedState(onLeave)
            val content = remember {
                ThumbnailsContent(
                    document,
                    currentPages = { canvas.currentPages },
                    rightToLeft = { canvas.layout?.mode?.rightToLeft == true },
                    onPage = {
                        currentOnLeave()
                        currentOnPage(it)
                    },
                )
            }
            PageThumbnails(content, gridPadding(bottom))
        }
    }
}

/** The table of contents of [document] as [canvas] shows it; choosing an entry calls [onTarget]. */
@Composable
internal fun rememberOutlinePanel(document: ShownDocument, canvas: DocumentCanvasState, onTarget: (LinkTarget) -> Unit): SidePanel {
    val currentOnTarget by rememberUpdatedState(onTarget)
    return remember(document, canvas) {
        SidePanel(R.string.viewer_outline) { bottom, onLeave ->
            val currentOnLeave by rememberUpdatedState(onLeave)
            val content = remember {
                OutlineContent(
                    document.contents.outline,
                    labels = { document.pageLabels },
                    place = { canvas.readingPlace },
                    onTarget = {
                        currentOnLeave()
                        currentOnTarget(it)
                    },
                )
            }
            OutlinePanel(content, bottom)
        }
    }
}

/**
 * The viewer's [document], with [panel] over it or beside it, if there is one. [modifier] is for both, so the document's
 * keys work in the panel too.
 */
@Composable
internal fun WithSidePanel(
    panel: SidePanel?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    document: @Composable BoxScope.() -> Unit,
) {
    val place = PanelPlace.current
    val beside = panel != null && place == PanelPlace.Beside
    // Always in a row, so the document stays the same one when the panel comes and goes.
    Row(modifier.fillMaxSize()) {
        // Beside the panel, the document no longer reaches the end edge.
        val taken = if (beside) ViewerBars.insets.only(WindowInsetsSides.End) else WindowInsets()
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .consumeWindowInsets(taken),
            content = document,
        )
        if (panel != null && beside) PanelBeside(panel, onClose)
    }
    if (panel != null) {
        when (place) {
            PanelPlace.Sheet -> PanelSheet(panel, onClose)
            PanelPlace.Over -> PanelSideSheet(panel, onClose)
            PanelPlace.Beside -> Unit
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PanelSheet(panel: SidePanel, onClose: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        // The panel scrolls on under the navigation bar, and leaves its room at its end.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        PanelTitle(panel, Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
        panel.body(ViewerBars.insets.asPaddingValues().calculateBottomPadding(), onClose)
    }
}

/** Slides in from the end edge; back, "Close" and a tap beside it close it. */
@Composable
private fun PanelSideSheet(panel: SidePanel, onClose: () -> Unit) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    val currentOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(shown) {
        snapshotFlow { shown.isIdle && !shown.currentState && !shown.targetState }.first { it }
        currentOnClose()
    }
    val close = { shown.targetState = false }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        StatusBarIconsOn(MaterialTheme.colorScheme.surfaceContainer)
        Box(
            Modifier
                .fillMaxSize()
                .semantics { testTagsAsResourceId = true }
                .pointerInput(Unit) { detectTapGestures { close() } },
        ) {
            val towardsEnd = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
            AnimatedVisibility(
                visibleState = shown,
                modifier = Modifier.align(Alignment.CenterEnd),
                enter = slideInHorizontally(tween(PANEL_ANIMATION_MS)) { it * towardsEnd },
                exit = slideOutHorizontally(tween(PANEL_ANIMATION_MS)) { it * towardsEnd },
            ) {
                // Takes the taps that miss its own content.
                PanelAtSide(panel, close, onLeave = onClose, Modifier.pointerInput(Unit) { detectTapGestures {} })
            }
        }
    }
}

/** The status bar's icons readable on [background], in the window of the dialog this is in. */
@Composable
private fun StatusBarIconsOn(background: Color) {
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    SideEffect { WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = background.luminance() > MIDDLE_LUMINANCE }
}

/** Beside the document, it stays while the reader goes places. */
@Composable
private fun PanelBeside(panel: SidePanel, onClose: () -> Unit) {
    Row {
        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        PanelAtSide(panel, onClose, onLeave = {})
    }
}

@Composable
private fun PanelAtSide(panel: SidePanel, onClose: () -> Unit, onLeave: () -> Unit, modifier: Modifier = Modifier) {
    val title = stringResource(panel.title)
    Surface(
        modifier = modifier
            .fillMaxHeight()
            .semantics { paneTitle = title },
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                .width(SIDE_PANEL_WIDTH),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ViewerBars.rowHeight)
                    .padding(start = 24.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PanelTitle(panel, Modifier.weight(1f))
                PlainButton(onClick = onClose) { Text(stringResource(R.string.viewer_close)) }
            }
            // A panel that takes the place of another starts afresh.
            key(panel) { panel.body(ViewerBars.insets.asPaddingValues().calculateBottomPadding(), onLeave) }
        }
    }
}

@Composable
private fun PanelTitle(panel: SidePanel, modifier: Modifier) {
    Text(
        text = stringResource(panel.title),
        modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** The paper starts where the title does: 16 dp here and the 8 dp around each paper. */
private fun gridPadding(bottom: Dp) = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottom + 16.dp)

/** Medium duration from docs/design.md section 6. */
private const val PANEL_ANIMATION_MS = 300
private val SIDE_PANEL_WIDTH = 360.dp

/** Dark icons on colors lighter than this. */
private const val MIDDLE_LUMINANCE = 0.5f
