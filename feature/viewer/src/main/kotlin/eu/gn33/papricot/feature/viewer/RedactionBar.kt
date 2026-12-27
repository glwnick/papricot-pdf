// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.coversInk
import eu.gn33.papricot.feature.viewer.canvas.pageName
import kotlinx.coroutines.delay
import eu.gn33.papricot.core.ui.R as UiR

/** Test tag of the bar to look through the marks for redaction with, and of its button that applies them. */
internal const val REDACTION_BAR_TAG: String = "redaction_bar"
internal const val REDACTION_APPLY_TAG: String = "redaction_apply"

/**
 * At the bottom, over the tool bar, while a tool marks for [redaction]: how many marks there are, the buttons to go through them
 * on [canvas], and the one to take out what they cover (docs/adr/0080-redaction.md). As search's bar.
 */
@Composable
internal fun BoxScope.RedactionBar(redaction: PageRedaction, canvas: DocumentCanvasState) {
    val list = redaction.list
    DisposableEffect(list) {
        list.open(canvas.currentPage)
        onDispose { list.close() }
    }
    val overTools = if (ToolBarPlace.current() == ToolBarPlace.Bottom) TOOL_BAR_COVER else 0.dp
    Surface(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(bottom = overTools)
            .padding(SearchResultsBar.MARGIN)
            .coversInk()
            .testTag(REDACTION_BAR_TAG),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(DividerDefaults.Thickness, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.heightIn(min = SearchResultsBar.HEIGHT).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val hasSome = list.rows.isNotEmpty()
            Count(redaction, Modifier.weight(1f, fill = false))
            val previous = stringResource(R.string.viewer_redact_previous)
            BarButton(R.drawable.ic_previous_24, previous, { redaction.goOn(canvas, forward = false) }, enabled = hasSome)
            val next = stringResource(R.string.viewer_redact_next)
            BarButton(R.drawable.ic_next_24, next, { redaction.goOn(canvas, forward = true) }, enabled = hasSome)
            PlainButton(
                onClick = { redaction.asking = RedactionDialog.Apply },
                modifier = Modifier.testTag(REDACTION_APPLY_TAG),
                enabled = hasSome,
            ) { Text(stringResource(R.string.viewer_redact_apply)) }
        }
    }
}

/** How many marks there are and which one the reader is at; TalkBack hears what that one covers as well. */
@Composable
private fun Count(redaction: PageRedaction, modifier: Modifier) {
    val rows = redaction.list.rows
    val index = redaction.currentIndex
    val current = index?.let(rows::getOrNull)
    val text = when {
        rows.isEmpty() -> stringResource(if (isLongLooking(redaction.list)) R.string.viewer_redact_looking else R.string.viewer_redact_none)
        index == null -> pluralStringResource(R.plurals.viewer_redact_marks, rows.size, rows.size)
        else -> stringResource(R.string.viewer_search_count, index + 1, rows.size)
    }
    val spoken = if (current == null) {
        text
    } else {
        val page = pageName(current.page, redaction.document.pageLabels)
        val words = redaction.wordsUnder(current.page, remember(current) { listOf(current.bounds) })
        if (words.isEmpty()) {
            stringResource(R.string.viewer_redact_spoken_place, text, page)
        } else {
            stringResource(R.string.viewer_redact_spoken, text, page, words)
        }
    }
    Text(
        text = text,
        modifier = modifier
            .widthIn(min = 80.dp)
            .padding(horizontal = 12.dp)
            .semantics {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            },
        // It may start with a number, which says nothing about its direction.
        style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
    )
}

/** Whether [list] is being read for longer than a moment. */
@Composable
private fun isLongLooking(list: DocumentAnnotationList): Boolean {
    val isReading = list.progress == DocumentAnnotationList.Progress.Reading
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(isReading) {
        isLong = false
        if (isReading) {
            delay(DocumentSearch.PROGRESS_MS)
            isLong = true
        }
    }
    return isLong && isReading
}

/** In the tool bar while a tool marks for [redaction]: the ways to mark many things at once. */
@Composable
internal fun MoreWaysToMark(redaction: PageRedaction) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        StyleButton(stringResource(R.string.viewer_redact_more), onClick = { isOpen = true }) {
            BitmapIcon(UiR.drawable.ic_find_in_page_24, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            val ask = { dialog: RedactionDialog ->
                isOpen = false
                redaction.asking = dialog
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.viewer_redact_find_menu)) }, onClick = { ask(RedactionDialog.Find) })
            DropdownMenuItem(text = { Text(stringResource(R.string.viewer_redact_pages_menu)) }, onClick = { ask(RedactionDialog.Pages) })
        }
    }
}
