// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.storage.Bookmark
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.FocusRingMinHeight
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.focusRing
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the list of bookmarks. */
const val BOOKMARKS_TAG: String = "bookmarks"

/** Test tag of the button that adds the bookmarks to the document's contents. */
const val BOOKMARKS_TO_CONTENTS_TAG: String = "bookmarks_to_contents"

/** The bookmarks of [document] as [canvas] shows it (ADR 0026), changed through [commands]; choosing one calls [onPage]. */
@Composable
internal fun rememberBookmarksPanel(
    document: ShownDocument,
    canvas: DocumentCanvasState,
    commands: BookmarkCommands,
    onPage: (page: Int) -> Unit,
): SidePanel {
    val currentOnPage by rememberUpdatedState(onPage)
    return remember(document, canvas, commands) {
        SidePanel(R.string.viewer_bookmarks) { bottom, onLeave ->
            val currentOnLeave by rememberUpdatedState(onLeave)
            BookmarksPanel(
                document,
                commands,
                currentPages = { canvas.currentPages },
                onPage = {
                    currentOnLeave()
                    currentOnPage(it)
                },
                bottom = bottom,
                // Over the page, the reader sees what came of it and can take it back.
                onAddToContents = { currentOnLeave() },
            )
        }
    }
}

/**
 * The bookmarks by page, marking those on the pages on screen ([currentPages]); each can be renamed and removed, and the
 * last one removed can be brought back where it was until the panel closes. In a PDF, they can be added to its contents.
 * As high as it can be from the start, like the other panels.
 */
@Composable
private fun BookmarksPanel(
    document: ShownDocument,
    commands: BookmarkCommands,
    currentPages: () -> IntRange,
    onPage: (page: Int) -> Unit,
    bottom: Dp,
    onAddToContents: () -> Unit,
) {
    val bookmarks = commands.bookmarks
    DisposableEffect(bookmarks) { onDispose { bookmarks.removed = null } }
    Box(Modifier.fillMaxSize()) {
        when (val state = bookmarks.state) {
            // Read in a moment from the database; nothing flashes meanwhile.
            BookmarksState.Reading -> Unit
            BookmarksState.NotKept -> PanelMessage(stringResource(R.string.viewer_bookmarks_not_kept), bottom)
            BookmarksState.Incognito -> PanelMessage(stringResource(R.string.viewer_bookmarks_incognito), bottom)
            BookmarksState.Unreadable -> PanelMessage(stringResource(R.string.viewer_bookmarks_unreadable), bottom)
            is BookmarksState.Kept -> {
                // The removed one takes its row even before the database reports it gone. A file that lost pages since keeps
                // the bookmarks beyond its end, for when they come back.
                val removed = bookmarks.removed
                val shown = (state.bookmarks.filterNot { it.page == removed?.page } + listOfNotNull(removed))
                    .filter { it.page < document.pageCount }
                    .sortedBy { it.page }
                if (shown.isEmpty()) {
                    PanelMessage(stringResource(R.string.viewer_bookmarks_none), bottom)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag(BOOKMARKS_TAG),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 16.dp),
                    ) {
                        if (commands.canAddToContents) {
                            item(key = CONTENTS_KEY) {
                                val kept = shown.filter { it != bookmarks.removed }
                                PlainButton(
                                    onClick = {
                                        commands.addToContents(kept)
                                        onAddToContents()
                                    },
                                    modifier = Modifier.padding(bottom = 4.dp).testTag(BOOKMARKS_TO_CONTENTS_TAG),
                                    enabled = kept.isNotEmpty(),
                                ) {
                                    Text(stringResource(R.string.viewer_bookmarks_to_contents))
                                }
                            }
                        }
                        items(shown, key = { it.page }) { bookmark ->
                            if (bookmark == bookmarks.removed) {
                                RemovedRow(bookmark, document, commands)
                            } else {
                                BookmarkRow(bookmark, document, commands, isCurrent = bookmark.page in currentPages(), onPage)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelMessage(text: String, bottom: Dp) {
    Text(
        text = text,
        modifier = Modifier
            .padding(start = 24.dp, top = 8.dp, end = 24.dp, bottom = bottom + 24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What a bookmark is called: its name, or else its page, as the top bar names it. */
@Composable
private fun titleOf(bookmark: Bookmark, document: ShownDocument): String = bookmark.name ?: pageCaption(bookmark.page, document.pageLabels)

/** A bookmark: its name and page, or its page alone; a tap goes there, and its menu renames or removes it. */
@Composable
private fun BookmarkRow(
    bookmark: Bookmark,
    document: ShownDocument,
    commands: BookmarkCommands,
    isCurrent: Boolean,
    onPage: (Int) -> Unit
) {
    val title = titleOf(bookmark, document)
    val onRow = if (isCurrent) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ROW_CORNER))
            .background(if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(role = Role.Button) { onPage(bookmark.page) }
            .semantics { selected = isCurrent }
            .heightIn(min = ROW_HEIGHT)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            // A name reads in its own language, whatever the app's.
            style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
            textAlign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) TextAlign.Left else TextAlign.Right,
            fontWeight = if (isCurrent) FontWeight.Medium else null,
            color = onRow,
            maxLines = MAX_TITLE_LINES,
            overflow = TextOverflow.Ellipsis,
        )
        if (bookmark.name != null) {
            val caption = pageCaption(bookmark.page, document.pageLabels)
            Text(
                text = pageName(bookmark.page, document.pageLabels),
                modifier = Modifier.padding(start = 16.dp).semantics { contentDescription = caption },
                style = MaterialTheme.typography.bodyMedium,
                color = if (isCurrent) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        RowMenu(bookmark, title, commands)
    }
}

/** Renaming and removing a bookmark called [title]. */
@Composable
private fun RowMenu(bookmark: Bookmark, title: String, commands: BookmarkCommands) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = Modifier.size(FocusRingMinHeight).focusRing(CircleShape, MaterialTheme.colorScheme.primary),
        ) {
            BitmapIcon(
                UiR.drawable.ic_more_vert_24,
                contentDescription = stringResource(R.string.viewer_bookmark_options, title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.viewer_bookmark_rename_menu)) },
                onClick = {
                    expanded = false
                    commands.naming = bookmark.page
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.viewer_bookmark_remove_menu)) },
                onClick = {
                    expanded = false
                    commands.removeInPanel(bookmark)
                },
            )
        }
    }
}

/** Where a bookmark was until the reader removed it, with a way to bring it back. */
@Composable
private fun RemovedRow(bookmark: Bookmark, document: ShownDocument, commands: BookmarkCommands) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.viewer_bookmark_removed_row, titleOf(bookmark, document)),
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = MAX_TITLE_LINES,
            overflow = TextOverflow.Ellipsis,
        )
        PlainButton(onClick = { commands.restore(bookmark) }) { Text(stringResource(R.string.viewer_undo)) }
    }
}

private const val MAX_TITLE_LINES = 3

/** The key of the list's first row, which no page has. */
private const val CONTENTS_KEY = -1
private val ROW_HEIGHT = 56.dp
private val ROW_CORNER = 28.dp
