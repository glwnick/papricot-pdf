// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.tappableElementIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.zIndex
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.IncognitoIndicator
import eu.gn33.papricot.core.ui.WithoutNavigationBarScrim
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PageCaption
import eu.gn33.papricot.feature.viewer.canvas.PageCaptionText
import eu.gn33.papricot.feature.viewer.canvas.ZOOM_STEP
import eu.gn33.papricot.feature.viewer.canvas.coversInk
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
 * The viewer's top bar: back, the document's [name] and [page], annotating it ([onAnnotate], for documents that can
 * have annotations), filling it in ([fill]: a button for a document with a form, else in the menu), searching it,
 * bookmarking the page ([bookmarked] says whether it is), and the overflow menu with everything else. It draws under the
 * status bar, and its [height] (with the status bar and the hairline below it) is what the canvas leaves free.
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
    onAnnotate: (() -> Unit)? = null,
    wholeEdits: List<WholeEdit> = emptyList(),
    onWholeEdit: (WholeEdit) -> Unit = {},
    fill: FillAction? = null,
    signed: Boolean = false,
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
                if (onAnnotate != null) {
                    BarButton(
                        UiR.drawable.ic_draw_24,
                        stringResource(R.string.viewer_annotate),
                        onAnnotate,
                        Modifier.testTag(ANNOTATE_BUTTON_TAG)
                    )
                }
                if (fill != null && fill.hasForm) {
                    BarButton(
                        UiR.drawable.ic_signature_24,
                        stringResource(R.string.viewer_fill),
                        fill.onFill,
                        Modifier.testTag(FILL_BUTTON_TAG)
                    )
                }
                BarButton(R.drawable.ic_search_24, stringResource(R.string.viewer_search), onSearch)
                BarButton(
                    if (bookmarked) R.drawable.ic_bookmark_filled_24 else R.drawable.ic_bookmark_24,
                    stringResource(if (bookmarked) R.string.viewer_bookmark_remove else R.string.viewer_bookmark_add),
                    onBookmark,
                    modifier = Modifier.testTag(BOOKMARK_BUTTON_TAG),
                )
                OverflowMenu(onPanel, onOpenClick, onZoom, onPrint, save, fill?.takeUnless { it.hasForm }?.onFill, signed) { closing ->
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
    onFill: (() -> Unit)?,
    signed: Boolean,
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
            for ((label, panel) in panels) {
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = closing { onPanel(panel) })
            }
            if (signed) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.viewer_signatures)) },
                    onClick = closing { onPanel(Panel.Signatures) }
                )
            }
            if (onFill != null) DropdownMenuItem(text = { Text(stringResource(R.string.viewer_fill)) }, onClick = closing(onFill))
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

/** The ways into the edit modes: annotating ([onAnnotate], for a PDF) and filling in ([fill], for a PDF). */
internal class EditEntries(val onAnnotate: (() -> Unit)?, val fill: FillAction?)

/** Into Fill & Sign mode ([onFill]); [hasForm] says the document has fields to fill in or sign, so it has a button of its own. */
internal class FillAction(val hasForm: Boolean, val onFill: () -> Unit)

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
    val info = document.properties.info
    val hasForm = document.hasFields
    return remember(onBack, onOpenClick, onSearch, canvas, scope, print, modes, info, hasForm) {
        val zoom: (Boolean) -> Unit = { zoomIn -> canvas.zoomStep(scope, if (zoomIn) ZOOM_STEP else 1 / ZOOM_STEP) }
        // Only a PDF has annotations and forms.
        val entries = if (info.version == null) {
            EditEntries(null, null)
        } else {
            EditEntries(modes.annotate::start, FillAction(hasForm, modes.fill::start))
        }
        DocumentBarActions(onBack, onOpenClick, onSearch, zoom, print, entries)
    }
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
        onAnnotate = actions.entries.onAnnotate,
        fill = actions.entries.fill,
        wholeEdits = wholeEdits?.offered.orEmpty(),
        onWholeEdit = { wholeEdits?.ask(it) },
        save = SaveMenu(
            onSave = changeActions.save.takeIf { changes.writable },
            canSave = changes.hasUnsavedChanges && !changes.saving,
            onSaveCopy = saveCopy,
            canSaveCopy = !changes.saving,
        ),
        signed = document.contents.signatures.hasAny,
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

/**
 * Shows or hides the status and navigation bars with the viewer's own bars. While hidden, a swipe from the edge shows
 * them for a moment, as Android does in other immersive apps; leaving the viewer shows them again.
 */
@Composable
internal fun SystemBars(shown: Boolean) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }
    if (window == null) return
    val controller = remember(window, view) { WindowInsetsControllerCompat(window, view) }
    DisposableEffect(controller) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
    LaunchedEffect(controller, shown) {
        if (shown) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * Behind 3-button navigation, the top bar's surface with a hairline toward the document, coming and going with the
 * bars, in place of the translucent scrim Android would draw over the pages there (docs/design.md section 2). Gesture
 * navigation has no buttons to back, so nothing is drawn under it. The navigation bar is at the bottom, or at a side
 * of a phone held sideways, so the sides here are the screen's own, whatever the layout direction.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NavigationBarBackdrop(shown: Boolean) {
    WithoutNavigationBarScrim()
    val navigation = WindowInsets.navigationBarsIgnoringVisibility
    val buttons = WindowInsets.tappableElementIgnoringVisibility
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bottom = with(density) { minOf(navigation.getBottom(this), buttons.getBottom(this)).toDp() }
    val left = with(density) { minOf(navigation.getLeft(this, direction), buttons.getLeft(this, direction)).toDp() }
    val right = with(density) { minOf(navigation.getRight(this, direction), buttons.getRight(this, direction)).toDp() }
    val surface = Modifier.background(MaterialTheme.colorScheme.surfaceContainer)
    val hairline = MaterialTheme.colorScheme.outlineVariant
    val slide = tween<IntOffset>(BAR_ANIMATION_MS)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(Modifier.fillMaxSize()) {
            if (bottom > 0.dp) {
                AnimatedVisibility(
                    shown,
                    Modifier.align(Alignment.BottomCenter),
                    slideInVertically(slide) { it },
                    slideOutVertically(slide) { it }
                ) {
                    Column(Modifier.fillMaxWidth().coversInk()) {
                        HorizontalDivider(thickness = DividerDefaults.Thickness, color = hairline)
                        Box(surface.fillMaxWidth().height(bottom))
                    }
                }
            }
            if (left > 0.dp) {
                AnimatedVisibility(
                    shown,
                    Modifier.align(Alignment.CenterStart),
                    slideInHorizontally(slide) { -it },
                    slideOutHorizontally(slide) { -it }
                ) {
                    Row(Modifier.fillMaxHeight().coversInk()) {
                        Box(surface.fillMaxHeight().width(left))
                        VerticalDivider(thickness = DividerDefaults.Thickness, color = hairline)
                    }
                }
            }
            if (right > 0.dp) {
                AnimatedVisibility(
                    shown,
                    Modifier.align(Alignment.CenterEnd),
                    slideInHorizontally(slide) { it },
                    slideOutHorizontally(slide) { it }
                ) {
                    Row(Modifier.fillMaxHeight().coversInk()) {
                        VerticalDivider(thickness = DividerDefaults.Thickness, color = hairline)
                        Box(surface.fillMaxHeight().width(right))
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Short duration from docs/design.md section 6, for bars coming and going. */
private const val BAR_ANIMATION_MS = 200
