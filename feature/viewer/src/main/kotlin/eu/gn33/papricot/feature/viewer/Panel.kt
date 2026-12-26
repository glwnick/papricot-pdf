// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Composable
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode

/** What the bar's menu opens: something over the document, or a side panel, which may stay beside it ([WithSidePanel]). */
internal enum class Panel(val isAtSide: Boolean = false) {
    None,
    GoToPage,
    Outline(isAtSide = true),
    Bookmarks(isAtSide = true),
    Annotations(isAtSide = true),
    Thumbnails(isAtSide = true),
    SearchResults(isAtSide = true),

    /** Opens from Fill & Sign mode's bar, and goes with the mode. */
    FormFields(isAtSide = true),
    Signatures(isAtSide = true),
    PageLayout,
    ReadingMode,
    ReadingOptions,
    Split,
    Pictures,
    Properties,
}

/**
 * Shows [panel] over [document]: the "Go to page" dialog ([goTo] a page), the page layout sheet ([mode], changed by
 * [onLayout]), the reading mode and reading options sheets ([reading]), the dialogs that split the document and make
 * pictures of it, from the [page] the reader is on, or the properties sheet, which tells that page's size.
 */
@Composable
internal fun OpenPanel(
    panel: Panel,
    document: ShownDocument,
    page: () -> Int,
    mode: LayoutMode,
    onLayout: (LayoutMode) -> Unit,
    reading: Reading,
    goTo: (page: Int) -> Unit,
    onClose: () -> Unit,
) {
    when (panel) {
        Panel.None, Panel.Outline, Panel.Bookmarks, Panel.Annotations, Panel.Thumbnails -> Unit
        Panel.SearchResults, Panel.FormFields, Panel.Signatures -> Unit
        Panel.GoToPage -> GoToPageDialog(document.pageLabels, onGo = { target -> onClose().also { goTo(target) } }, onDismiss = onClose)
        Panel.PageLayout -> PageLayoutSheet(mode, onChange = onLayout, onDismiss = onClose)
        Panel.ReadingMode -> ReadingModeSheet(reading.colors, onChange = reading.onChange, onDismiss = onClose)
        Panel.ReadingOptions -> ReadingOptionsSheet(reading.options, onChange = reading.onOptionsChange, onDismiss = onClose)
        Panel.Split -> SplitDialog(document, onDismiss = onClose)
        Panel.Pictures -> PicturesDialog(document, page, onDismiss = onClose)
        Panel.Properties -> PropertiesSheet(document, page, onDismiss = onClose)
    }
}

/** The side panel [chosen], if it is one, which goes to places in [document] as [canvas] shows it. */
@Composable
internal fun rememberSidePanel(
    chosen: Panel,
    document: ShownDocument,
    canvas: DocumentCanvasState,
    links: LinkFollower,
    search: SearchMode,
    tour: FieldTour,
    bookmarks: BookmarkCommands,
    goToPage: (page: Int) -> Unit,
    onAnnotation: (ListedAnnotation) -> Unit,
): SidePanel? = when (chosen) {
    Panel.Thumbnails -> rememberThumbnails(document, canvas, goToPage)
    Panel.Outline -> rememberOutlinePanel(document, canvas) { links.follow(it, keepPlace = false) }
    Panel.Bookmarks -> rememberBookmarksPanel(document, canvas, bookmarks, goToPage)
    Panel.Annotations -> rememberAnnotationsPanel(document, canvas, onAnnotation)
    Panel.SearchResults -> rememberSearchResultsPanel(document, search)
    Panel.FormFields -> rememberFieldListPanel(document, canvas, tour)
    Panel.Signatures -> rememberSignaturesPanel(document)
    else -> null
}
