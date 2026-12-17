// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.FocusRingMinHeight
import eu.gn33.papricot.core.ui.focusRing
import eu.gn33.papricot.feature.viewer.canvas.PagePoint
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.max
import kotlin.math.min

/** Test tag of the list of a document's table of contents. */
internal const val OUTLINE_TAG: String = "outline"

/** What the table of contents shows: the document's [outline], marking the section the reader is in ([place]). */
@Stable
internal class OutlineContent(
    val outline: DocumentOutline,
    val labels: () -> PageLabels,
    val place: () -> PagePoint,
    val onTarget: (LinkTarget) -> Unit,
)

/** The document's table of contents (ADR 0021), read when it is first shown; [bottom] is the room to leave below it. */
@Composable
internal fun OutlinePanel(content: OutlineContent, bottom: Dp) {
    LaunchedEffect(content, content.outline.version()) { content.outline.read() }
    // As high as it can be from the start: a sheet that first fits less opens to its full height once there is more, and one
    // that follows its content moves when sections open and close.
    Box(Modifier.fillMaxSize()) {
        when (val state = content.outline.state) {
            null, OutlineState.Reading -> AfterShortDelay {
                CircularProgressIndicator(Modifier.align(Alignment.TopCenter).padding(top = 24.dp))
            }
            OutlineState.Unreadable -> OutlineMessage(stringResource(R.string.viewer_outline_unreadable), bottom)
            is OutlineState.Read ->
                if (state.outline.entries.isEmpty()) {
                    OutlineMessage(stringResource(R.string.viewer_outline_none), bottom)
                } else {
                    OutlineList(state.outline, content, bottom)
                }
        }
    }
}

@Composable
private fun OutlineMessage(text: String, bottom: Dp) {
    Text(
        text = text,
        modifier = Modifier
            .padding(start = 24.dp, top = 8.dp, end = 24.dp, bottom = bottom + 24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Which entries of [outline] are open, and which one is marked. */
@Stable
private class OpenEntries(val outline: Outline, private val content: OutlineContent) {
    private val section by derivedStateOf { outline.sectionAt(content.place(), content.outline.chosen) }

    /** Opens around the section the reader is in, and otherwise as they left it. */
    private var open by mutableStateOf(
        (content.outline.open ?: outline.openAtFirst()) + section?.let { outline.above(it).map(OutlineEntry::index).toSet() }.orEmpty(),
    )

    val shown: List<OutlineEntry> by derivedStateOf { outline.shown(open) }

    /** The section the reader is in, or where that is not shown the closest entry above it that is; null for none. */
    val marked: OutlineEntry? by derivedStateOf {
        section?.let { current -> outline.above(current).lastOrNull { it.index !in open } ?: current }
    }

    val markedRow: Int get() = marked?.let { entry -> shown.binarySearchBy(entry.index) { it.index } } ?: -1

    fun isOpen(entry: OutlineEntry): Boolean = entry.index in open

    fun toggle(entry: OutlineEntry) {
        open = if (entry.index in open) open - entry.index else open + entry.index
        content.outline.open = open
    }
}

@Composable
private fun OutlineList(outline: Outline, content: OutlineContent, bottom: Dp) {
    val entries = remember(outline, content) { OpenEntries(outline, content) }
    // The section the reader is in has what comes before it above it.
    val list = rememberLazyListState(max(0, entries.markedRow - ROWS_BEFORE))
    FollowSection(entries, list)
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(OUTLINE_TAG),
        state = list,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 16.dp),
    ) {
        items(entries.shown, key = { it.index }, contentType = { null }) { entry -> OutlineRow(entry, entries, content) }
    }
}

/** Keeps the marked entry in view when the reader moves on, while they do not scroll the [list] itself. */
@Composable
private fun FollowSection(entries: OpenEntries, list: LazyListState) {
    LaunchedEffect(entries, list) {
        snapshotFlow { entries.marked }.collectLatest {
            val row = entries.markedRow
            // Without visible rows it was not laid out yet, and opens at the entry anyway.
            val canMove = row >= 0 && list.layoutInfo.visibleItemsInfo.isNotEmpty() && !list.isScrollInProgress
            if (canMove && !list.showsWhole(row)) list.scrollToItem(max(0, row - ROWS_BEFORE))
        }
    }
}

private fun LazyListState.showsWhole(row: Int): Boolean {
    val end = layoutInfo.viewportEndOffset - layoutInfo.afterContentPadding
    return layoutInfo.visibleItemsInfo.any { it.index == row && it.offset >= 0 && it.offset + it.size <= end }
}

/** An entry: a button that opens what is below it, its title, and its page. A tap goes there, or opens it if it leads nowhere. */
@Composable
private fun OutlineRow(entry: OutlineEntry, entries: OpenEntries, content: OutlineContent) {
    val isMarked = entries.marked == entry
    val page = (entry.target as? LinkTarget.Page)?.page?.value
    val onClick = when {
        entry.target != null -> (
            {
                content.outline.chosen = entry.index
                content.onTarget(entry.target)
            }
            )
        entry.hasChildren -> ({ entries.toggle(entry) })
        else -> null
    }
    val clickable = if (onClick == null) {
        Modifier.semantics(mergeDescendants = true) {}
    } else {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    }
    val nested = entries.outline.isNested
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ROW_CORNER))
            .background(if (isMarked) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .then(clickable)
            .semantics { selected = isMarked }
            .heightIn(min = 48.dp)
            .padding(start = INDENT * min(entry.depth, MAX_INDENTS) + if (nested) 0.dp else 12.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.hasChildren) OpenButton(entry, entries) else if (nested) Spacer(Modifier.width(48.dp))
        EntryTitle(entry, isMarked, Modifier.weight(1f).padding(vertical = 8.dp))
        if (page != null) {
            val caption = pageCaption(page, content.labels())
            Text(
                text = pageName(page, content.labels()),
                modifier = Modifier.padding(start = 16.dp).semantics { contentDescription = caption },
                style = MaterialTheme.typography.bodyMedium,
                color = if (isMarked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

/** Reads in the document's language, whatever the app's, and stays next to its arrow. */
@Composable
private fun EntryTitle(entry: OutlineEntry, isMarked: Boolean, modifier: Modifier) {
    val style = if (entry.depth == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
    Text(
        text = entry.title.ifEmpty { stringResource(R.string.viewer_outline_untitled) },
        modifier = modifier,
        style = style.copy(textDirection = TextDirection.Content),
        textAlign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) TextAlign.Left else TextAlign.Right,
        fontWeight = if (isMarked) FontWeight.Medium else null,
        color = if (isMarked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        maxLines = MAX_TITLE_LINES,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun OpenButton(entry: OutlineEntry, entries: OpenEntries) {
    val isOpen = entries.isOpen(entry)
    IconButton(
        onClick = { entries.toggle(entry) },
        modifier = Modifier.size(FocusRingMinHeight).focusRing(CircleShape, MaterialTheme.colorScheme.primary),
    ) {
        BitmapIcon(
            if (isOpen) R.drawable.ic_section_open_24 else R.drawable.ic_section_closed_24,
            contentDescription = stringResource(if (isOpen) R.string.viewer_outline_close else R.string.viewer_outline_open, entry.title),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Rows above the marked one when the list goes to it. */
private const val ROWS_BEFORE = 2
private const val MAX_TITLE_LINES = 4

/** Deeper levels are indented no further, so their titles keep room on a phone. */
private const val MAX_INDENTS = 5
private val INDENT = 16.dp
private val ROW_CORNER = 24.dp
