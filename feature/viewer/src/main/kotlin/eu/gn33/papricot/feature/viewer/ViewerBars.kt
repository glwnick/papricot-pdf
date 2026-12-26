// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.zIndex
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.IncognitoIndicator
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PageCaption
import eu.gn33.papricot.feature.viewer.canvas.PageCaptionText
import eu.gn33.papricot.feature.viewer.canvas.ZOOM_STEP
import eu.gn33.papricot.feature.viewer.canvas.pageCaptions
import eu.gn33.papricot.feature.viewer.canvas.zoomStep
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The bars the viewer draws over the document: the system bars and its own top bar. Their sizes are the same whether
 * they are shown or not, so the canvas keeps a fixed padding for them and showing or hiding them never moves a page.
 */
@OptIn(ExperimentalLayoutApi::class)
internal object ViewerBars {
    /** The system bars and the display cutout, at their size when shown, even while hidden. */
    val insets: WindowInsets
        @Composable get() = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)

    /**
     * The height of the top bar's own row: Material's 64 dp, or more when large fonts need it for the two lines of
     * the title and page; the row has 8 dp above and below its text (docs/design.md section 2.1).
     */
    val rowHeight: Dp
        @Composable @ReadOnlyComposable
        get() {
            val typography = MaterialTheme.typography
            val text = with(LocalDensity.current) {
                typography.titleMedium.lineHeight.toDp() + typography.bodySmall.lineHeight.toDp()
            }
            return max(TopAppBarDefaults.TopAppBarExpandedHeight, text + BAR_TEXT_PADDING * 2)
        }

    private val BAR_TEXT_PADDING = 8.dp
}

/** Test tag of the viewer's top bar. */
internal const val VIEWER_TOP_BAR_TAG: String = "viewer_top_bar"

/** Test tag of the top bar's button into annotate mode. */
internal const val ANNOTATE_BUTTON_TAG: String = "annotate_button"

/** Test tag of the top bar's button into Fill & Sign mode, for documents with a form. */
internal const val FILL_BUTTON_TAG: String = "fill_button"

/** Test tag of the top bar's bookmark button. */
internal const val BOOKMARK_BUTTON_TAG: String = "bookmark_button"

/**
 * The viewer's top bar: back, the document's [name] and [page], on wide windows the [modes] it can be changed in, which
 * narrow ones have in the [ModeBar], searching it, bookmarking the page ([bookmarked] says whether it is), and the
 * overflow menu with everything else. It draws under the status bar, and its [height] (with the status bar and the
 * hairline below it) is what the canvas leaves free.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ViewerTopBar(
    name: String,
    page: PageCaption,
    height: Dp,
    onBack: () -> Unit,
    onOpenClick: () -> Unit,
    onPanel: (Panel) -> Unit,
    modifier: Modifier = Modifier,
    onSearch: () -> Unit = {},
    bookmarked: Boolean = false,
    onBookmark: () -> Unit = {},
    onZoom: (zoomIn: Boolean) -> Unit = {},
    onPrint: (() -> Unit)? = null,
    save: SaveMenu? = null,
    modes: List<BarItem> = emptyList(),
    wholeEdits: List<WholeEdit> = emptyList(),
    onWholeEdit: (WholeEdit) -> Unit = {},
    morePanels: List<Pair<Int, Panel>> = emptyList(),
) {
    Column(modifier.testTag(VIEWER_TOP_BAR_TAG)) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    PageCaptionText(page, MaterialTheme.typography.bodySmall, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            navigationIcon = {
                BarButton(UiR.drawable.ic_arrow_back_24, stringResource(R.string.viewer_back), onBack)
            },
            actions = {
                IncognitoIndicator()
                for (mode in modes) BarButton(mode.icon, stringResource(mode.label), mode.onClick, Modifier.testTag(mode.tag))
                BarButton(R.drawable.ic_search_24, stringResource(R.string.viewer_search), onSearch)
                BarButton(
                    if (bookmarked) R.drawable.ic_bookmark_filled_24 else R.drawable.ic_bookmark_24,
                    stringResource(if (bookmarked) R.string.viewer_bookmark_remove else R.string.viewer_bookmark_add),
                    onBookmark,
                    modifier = Modifier.testTag(BOOKMARK_BUTTON_TAG),
                )
                OverflowMenu(onPanel, onOpenClick, onZoom, onPrint, save, morePanels) { closing ->
                    for (edit in wholeEdits) {
                        DropdownMenuItem(text = { Text(stringResource(edit.menu)) }, onClick = closing { onWholeEdit(edit) })
                    }
                }
            },
            expandedHeight = height,
            windowInsets = ViewerBars.insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        HorizontalDivider(thickness = DividerDefaults.Thickness, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** The bar's last button: commands that need no button of their own, with the document's whole [edits] among them. */
@Composable
private fun OverflowMenu(
    onPanel: (Panel) -> Unit,
    onOpenClick: () -> Unit,
    onZoom: (zoomIn: Boolean) -> Unit,
    onPrint: (() -> Unit)?,
    save: SaveMenu?,
    morePanels: List<Pair<Int, Panel>>,
    edits: @Composable (closing: (() -> Unit) -> () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        BarButton(UiR.drawable.ic_more_vert_24, stringResource(R.string.viewer_more_options), onClick = { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            // Every command but zooming, which may be wanted again at once, closes the menu.
            val closing = { command: () -> Unit ->
                {
                    expanded = false
                    command()
                }
            }
            val panels = listOf(
                R.string.viewer_go_to_page_menu to Panel.GoToPage,
                R.string.viewer_outline to Panel.Outline,
                R.string.viewer_bookmarks to Panel.Bookmarks,
                R.string.viewer_annotations to Panel.Annotations,
                R.string.viewer_thumbnails to Panel.Thumbnails,
                R.string.viewer_page_layout_menu to Panel.PageLayout,
                R.string.viewer_reading_mode_menu to Panel.ReadingMode,
                R.string.viewer_reading_options_menu to Panel.ReadingOptions,
            )
            for ((label, panel) in panels + morePanels) {
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = closing { onPanel(panel) })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.viewer_zoom_in)) }, onClick = { onZoom(true) })
            DropdownMenuItem(text = { Text(stringResource(R.string.viewer_zoom_out)) }, onClick = { onZoom(false) })
            if (save?.onSave != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.viewer_save)) },
                    onClick = closing(save.onSave),
                    enabled = save.canSave
                )
            }
            if (save != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.viewer_save_copy)) },
                    onClick = closing(save.onSaveCopy),
                    enabled = save.canSaveCopy,
                )
            }
            edits(closing)
            if (onPrint != null) {
                DropdownMenuItem(text = { Text(stringResource(R.string.viewer_print_menu)) }, onClick = closing(onPrint))
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.viewer_properties_menu)) },
                onClick = closing { onPanel(Panel.Properties) },
            )
            DropdownMenuItem(text = { Text(stringResource(R.string.viewer_open_another)) }, onClick = closing(onOpenClick))
        }
    }
}

/**
 * Saving in the menu (docs/adr/0036-saving.md): "Save" ([onSave], null for a document that can only be saved into a
 * copy), which [canSave] while there are changes to save, and "Save a copy…", which [canSaveCopy] unless a save is on.
 */
internal class SaveMenu(val onSave: (() -> Unit)?, val canSave: Boolean, val onSaveCopy: () -> Unit, val canSaveCopy: Boolean)

/** What the top bar of a document does besides opening panels and bookmarking. */
internal class DocumentBarActions(
    val onBack: () -> Unit,
    val onOpenClick: () -> Unit,
    val onSearch: () -> Unit,
    val onZoom: (zoomIn: Boolean) -> Unit,
    val onPrint: (() -> Unit)?,
    val entries: EditEntries,
)

/** The ways into the edit modes: annotating, filling in and signing, and organizing the pages; none for what is no PDF. */
internal class EditEntries(val onAnnotate: (() -> Unit)? = null, val onFill: (() -> Unit)? = null, val onOrganize: (() -> Unit)? = null)

/**
 * The top bar's actions, zooming [canvas], printing [document], and starting its edit [modes]; remembered, so the bar
 * is not composed again for new ones that do the same.
 */
@Composable
internal fun rememberDocumentBarActions(
    onBack: () -> Unit,
    onOpenClick: () -> Unit,
    onSearch: () -> Unit,
    canvas: DocumentCanvasState,
    document: ShownDocument,
    modes: EditModes,
): DocumentBarActions {
    val scope = rememberCoroutineScope()
    val print = rememberPrint(document)
    return remember(onBack, onOpenClick, onSearch, canvas, scope, print, modes, document) {
        val zoom: (Boolean) -> Unit = { zoomIn -> canvas.zoomStep(scope, if (zoomIn) ZOOM_STEP else 1 / ZOOM_STEP) }
        DocumentBarActions(onBack, onOpenClick, onSearch, zoom, print, modes.entries(document))
    }
}

/** The ways into these modes for [document]: only a PDF has annotations, forms and pages to change. */
internal fun EditModes.entries(document: ShownDocument): EditEntries = when {
    document.properties.info.version == null -> EditEntries()
    // The engine changes the pages of no document larger than this.
    document.pageCount > DocumentEdit.MAX_PAGES -> EditEntries(annotate::start, fill::start)
    else -> EditEntries(annotate::start, fill::start, organize::start)
}

/** The top bar of [document]: its name and the page [canvas] shows, back, searching, bookmarking it, and the menu. */
@Composable
internal fun DocumentTopBar(
    document: ShownDocument,
    canvas: DocumentCanvasState,
    bookmarks: BookmarkCommands,
    rowHeight: Dp,
    actions: DocumentBarActions,
    onPanel: (Panel) -> Unit,
    changeActions: ChangeActions = ChangeActions.None,
    saveCopy: () -> Unit = {},
    wholeEdits: WholeEditCommands? = null,
) {
    val changes = document.changes
    ViewerTopBar(
        document.name,
        pageCaptions(canvas.currentPage, document.pageLabels),
        rowHeight,
        actions.onBack,
        actions.onOpenClick,
        onPanel,
        onSearch = actions.onSearch,
        bookmarked = bookmarks.bookmarks.on(canvas.currentPage) != null,
        onBookmark = { bookmarks.toggle(canvas.currentPage) },
        onZoom = actions.onZoom,
        onPrint = actions.onPrint,
        modes = if (ToolBarPlace.current() == ToolBarPlace.Side) modeItems(actions.entries) else emptyList(),
        wholeEdits = wholeEdits?.offered.orEmpty(),
        onWholeEdit = { wholeEdits?.ask(it) },
        save = SaveMenu(
            onSave = changeActions.save.takeIf { changes.writable },
            canSave = changes.hasUnsavedChanges && !changes.saving,
            onSaveCopy = saveCopy,
            canSaveCopy = !changes.saving,
        ),
        morePanels = listOfNotNull(
            (R.string.viewer_signatures to Panel.Signatures).takeIf { document.contents.signatures.hasAny },
            (R.string.viewer_split_menu to Panel.Split).takeIf { document.properties.info.version != null && document.pageCount > 1 },
            R.string.viewer_pictures_menu to Panel.Pictures,
        ),
    )
}

/** The top bar, sliding in and out over the document; first in focus order. */
@Composable
internal fun TopBarOverDocument(shown: Boolean, bar: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = shown,
        modifier = Modifier.zIndex(1f),
        enter = slideInVertically(tween(BAR_ANIMATION_MS)) { -it },
        exit = slideOutVertically(tween(BAR_ANIMATION_MS)) { -it },
    ) {
        bar()
    }
}

/** An icon button with its [label] as content description and tooltip (docs/design.md section 5), drawn cheaply. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BarButton(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Color.Unspecified,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, modifier = modifier, enabled = enabled) {
            BitmapIcon(icon, contentDescription = label, tint = tint.takeOrElse { LocalContentColor.current })
        }
    }
}

/** Short duration from docs/design.md section 6, for bars coming and going. */
internal const val BAR_ANIMATION_MS = 200
