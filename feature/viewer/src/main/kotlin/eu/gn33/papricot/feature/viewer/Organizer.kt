// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.ui.IncognitoIndicator
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.LocalPageColors
import eu.gn33.papricot.feature.viewer.canvas.PageColors
import eu.gn33.papricot.feature.viewer.canvas.pageCaptions
import kotlin.math.max
import kotlin.math.roundToInt
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the organizer's grid of pages. */
internal const val ORGANIZE_GRID_TAG: String = "organize_grid"

/** Test tag of the organizer's top bar. */
internal const val ORGANIZE_TOP_BAR_TAG: String = "organize_top_bar"

internal const val ORGANIZE_MOVE_TAG: String = "organize_move"
internal const val ORGANIZE_RIGHT_TAG: String = "organize_right"
internal const val ORGANIZE_EXTRACT_TAG: String = "organize_extract"
internal const val ORGANIZE_DUPLICATE_TAG: String = "organize_duplicate"
internal const val ORGANIZE_DELETE_TAG: String = "organize_delete"

/** What the organizer shows: the [document], the page the reader was on ([currentPage]), and whether it reads from right to left. */
internal class OrganizerContent(val document: ShownDocument, val currentPage: Int, val rightToLeft: Boolean)

/**
 * The pages of the document as a grid over it, to select, move, turn, copy and delete while organize [mode] is on
 * (docs/adr/0066-organizing-pages.md): a tap selects a page, and one held is dragged to its place. The bar at the bottom
 * does all of it without dragging, to the pages selected; [barHeight] is the height of the top bar's row.
 */
@Composable
internal fun Organizer(mode: OrganizeMode, content: OrganizerContent, messages: SnackbarHostState, barHeight: Dp) {
    val document = content.document
    val title = stringResource(R.string.viewer_organize)
    val extract = rememberExtracting(document) { mode.selection.pages }
    val focus = remember { FocusRequester() }
    Surface(
        // It has the keyboard's focus itself at first, as a button takes none while the reader uses their fingers.
        modifier = Modifier.fillMaxSize().organizeKeys(mode).focusRequester(focus).focusTarget().semantics { paneTitle = title },
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column {
            OrganizeTopBar(mode, content, barHeight)
            Box(Modifier.weight(1f)) {
                PagesGrid(mode, content)
                Said(mode.said)
                ViewerMessages(messages, aboveBar = true)
            }
            // What can be done to the pages selected, or while there are none, what can come in.
            BottomBar(if (mode.selection.isEmpty) insertActions(document.insertion) else pageActions(mode, extract))
        }
    }
    LaunchedEffect(focus) { focus.requestFocus() }
    // Not for a selection that did not come back with it.
    if (mode.askingWhere && mode.canMove) {
        MovePagesDialog(mode.selection.pages.size, document.pageLabels, { mode.move(mode.selection.pages, it) }, mode::stopAsking)
    }
    InsertionDialogs(document, content.currentPage.coerceIn(0, mode.pageCount - 1), messages)
    OrganizeBackHandler(mode)
}

/** While [mode] is on, the organizer over the [document] that [canvas] shows, its pages in the reading [colors] and its place in [look]. */
@Composable
internal fun OrganizerOver(
    mode: OrganizeMode,
    document: ShownDocument,
    canvas: DocumentCanvasState,
    colors: ReadingColors,
    look: OrganizerLook,
) {
    if (!mode.isOn) return
    LaunchedEffect(mode) { look.onOpen() }
    CompositionLocalProvider(LocalPageColors provides PageColors.of(colors)) {
        val content = remember(document) { OrganizerContent(document, canvas.currentPage, canvas.layout?.mode?.rightToLeft == true) }
        Organizer(mode, content, look.messages, look.barHeight)
    }
}

/** Where the organizer shows [messages], the height of its top bar's row, and what runs as it opens. */
internal class OrganizerLook(val messages: SnackbarHostState, val barHeight: Dp, val onOpen: () -> Unit)

/** Nothing of this is seen, read by TalkBack or focused, as something covers all of it; it stays as it is behind that. */
internal fun Modifier.covered(): Modifier = drawWithContent {}.focusProperties { canFocus = false }.clearAndSetSemantics {}

/** Says [words] to TalkBack as they change; nothing is seen. */
@Composable
private fun Said(words: String) {
    Box(
        Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            // Something without words would be read as having no name.
            if (words.isNotEmpty()) contentDescription = words
        }
    )
}

/** What can be done to the pages selected. */
private fun pageActions(mode: OrganizeMode, extract: () -> Unit): List<BarItem> {
    val any = !mode.selection.isEmpty
    return listOf(
        BarItem(R.string.viewer_pages_move, UiR.drawable.ic_swap_vert_24, ORGANIZE_MOVE_TAG, mode.canMove, mode::askWhere),
        BarItem(R.string.viewer_pages_rotate, UiR.drawable.ic_rotate_right_24, ORGANIZE_RIGHT_TAG, any) { mode.rotate(TO_THE_RIGHT) },
        BarItem(
            R.string.viewer_pages_duplicate,
            UiR.drawable.ic_content_copy_24,
            ORGANIZE_DUPLICATE_TAG,
            mode.canDuplicate,
            mode::duplicate
        ),
        BarItem(R.string.viewer_pages_extract, UiR.drawable.ic_file_export_24, ORGANIZE_EXTRACT_TAG, any, extract),
        BarItem(R.string.viewer_pages_delete, UiR.drawable.ic_delete_24, ORGANIZE_DELETE_TAG, mode.canDelete, mode::delete),
    )
}

/** The organizer's top bar, in the place of the reading one and as high: done, how many pages are selected, all of them, undo and redo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OrganizeTopBar(mode: OrganizeMode, content: OrganizerContent, height: Dp) {
    val document = content.document
    val selected = mode.selection.pages.size
    // Over the pages: one of which only an edge shows counts as 48 dp high, which would cut the buttons above it for TalkBack.
    Column(Modifier.zIndex(1f).testTag(ORGANIZE_TOP_BAR_TAG)) {
        TopAppBar(
            title = {
                val hint = if (selected == 0) {
                    stringResource(R.string.viewer_organize_hint)
                } else {
                    pluralStringResource(R.plurals.viewer_pages_selected, selected, selected)
                }
                AnnotateTitle(document.name, hint, pageCaptions(content.currentPage, document.pageLabels))
            },
            navigationIcon = {
                BarButton(UiR.drawable.ic_check_24, stringResource(R.string.viewer_organize_done), mode::done)
            },
            actions = {
                IncognitoIndicator()
                val all = selected == mode.pageCount
                BarButton(
                    UiR.drawable.ic_select_all_24,
                    stringResource(if (all) R.string.viewer_pages_select_none else R.string.viewer_pages_select_all),
                    if (all) mode.selection::clear else mode.selection::selectAll,
                )
                BarButton(UiR.drawable.ic_undo_24, stringResource(R.string.viewer_undo), mode::undo, enabled = mode.canUndo)
                BarButton(UiR.drawable.ic_redo_24, stringResource(R.string.viewer_redo), mode::redo, enabled = mode.canRedo)
            },
            expandedHeight = height,
            windowInsets = ViewerBars.insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        HorizontalDivider(thickness = DividerDefaults.Thickness, color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** The pages, in the document's own reading direction, and the ones being dragged over them. */
@Composable
private fun PagesGrid(mode: OrganizeMode, content: OrganizerContent) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Horizontal))) {
        val wide = maxWidth >= WIDE
        val margin = if (wide) 24.dp else 16.dp
        val least = if (wide) MIN_CELL_WIDTH_WIDE else MIN_CELL_WIDTH
        val width = maxWidth - margin * 2
        val columns = max(1, ((width + CELL_GAP) / (least + CELL_GAP)).toInt())
        val cell = (width - CELL_GAP * (columns - 1)) / columns
        val box = with(LocalDensity.current) { pictureBox((cell - PAPER_MARGIN * 2).roundToPx()) }
        // The row before the current page's is at the top, so there is something to see on both sides.
        val grid = rememberLazyGridState(max(0, (content.currentPage / columns - 1) * columns))
        val drag = remember(mode, grid, content.rightToLeft) { PageDrag(mode, grid) { content.rightToLeft } }
        val haptics = LocalHapticFeedback.current
        val inserted = content.document.insertion.inserted
        LaunchedEffect(inserted) {
            if (inserted.isEmpty()) return@LaunchedEffect
            val first = mode.showInserted(inserted) ?: return@LaunchedEffect
            grid.animateScrollToItem(first)
        }
        RenderThumbnails(content.document, grid, box) { if (drag.isActive) drag.held else null }
        ScrollAtEdges(drag, grid)
        CompositionLocalProvider(LocalLayoutDirection provides if (content.rightToLeft) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            // Reading these here has every page composed again as pages move, with its new number.
            val ids = content.document.changes.pageIds
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(ORGANIZE_GRID_TAG)
                    .dragsPages(drag) { haptics.performHapticFeedback(HapticFeedbackType.LongPress) },
                state = grid,
                contentPadding = PaddingValues(horizontal = margin, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(CELL_GAP),
                verticalArrangement = Arrangement.spacedBy(CELL_GAP),
            ) {
                items(ids.pageCount, key = ids::idOf, contentType = { null }) { page ->
                    OrganizedPage(page, mode, content.document, box, dragged = page in drag.pages, Modifier.animateItem())
                }
            }
            DropLine(drag, grid, content.rightToLeft)
        }
        if (drag.isActive) DraggedPages(drag, content.document, box)
    }
}

/** Where the pages dragged go: a line between two pages. */
@Composable
private fun DropLine(drag: PageDrag, grid: LazyGridState, rightToLeft: Boolean) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val place = drag.place ?: return@Canvas
        val cell = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == place.cell } ?: return@Canvas
        val beside = CELL_GAP.toPx() / 2
        val x = if (place.atEnd != rightToLeft) cell.offset.x + cell.size.width + beside else cell.offset.x - beside
        drawLine(
            color,
            Offset(x, cell.offset.y.toFloat()),
            Offset(x, (cell.offset.y + cell.size.height).toFloat()),
            DROP_LINE.toPx(),
            StrokeCap.Round,
        )
    }
}

/** The page held, under the finger, with how many go with it. */
@Composable
private fun DraggedPages(drag: PageDrag, document: ShownDocument, box: IntSize) {
    val held = drag.held ?: return
    val width = with(LocalDensity.current) { box.width.toDp() }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .offset { IntOffset(drag.finger.x.roundToInt() - box.width / 2, drag.finger.y.roundToInt() - box.height / 2) }
                .width(width)
                .clearAndSetSemantics {},
        ) {
            PagePicture(held, document, box, MaterialTheme.colorScheme.primary, Modifier.fillMaxWidth())
            if (drag.pages.size > 1) {
                Surface(
                    Modifier.align(Alignment.TopEnd).offset(BADGE_REACH, -BADGE_REACH),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        pluralStringResource(R.plurals.viewer_pages_dragged, drag.pages.size, drag.pages.size),
                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

private const val TO_THE_RIGHT = 1

/** Three columns on phones, and larger pages where there is room. */
private val MIN_CELL_WIDTH = 96.dp
private val MIN_CELL_WIDTH_WIDE = 136.dp
private val WIDE = 600.dp
private val CELL_GAP = 8.dp
private val DROP_LINE = 4.dp

/** How far the number of pages dragged reaches over the corner of the one held. */
private val BADGE_REACH = 12.dp
