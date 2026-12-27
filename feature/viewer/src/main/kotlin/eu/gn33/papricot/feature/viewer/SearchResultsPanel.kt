// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.SearchExcerpt
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import kotlin.math.max

/** Test tag of the list of what a search found. */
internal const val SEARCH_RESULTS_TAG: String = "search_results"

/** What [mode] has found in [document]; choosing a match goes to it. */
@Composable
internal fun rememberSearchResultsPanel(document: ShownDocument, mode: SearchMode): SidePanel = remember(document, mode) {
    SidePanel(R.string.viewer_search_results) { bottom, onLeave ->
        val currentOnLeave by rememberUpdatedState(onLeave)
        val results = mode.search.results
        // Beside the document, the reader may type on with the list open.
        Column(Modifier.fillMaxSize().imePadding()) {
            if (results != null) {
                Text(
                    text = results.countText(),
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ResultList(results, document.pageLabels, bottom) {
                    currentOnLeave()
                    mode.search.goTo(it)
                }
            }
        }
    }
}

@Composable
private fun ResultList(results: SearchResults, labels: PageLabels, bottom: Dp, onHit: (FoundHit) -> Unit) {
    // The match the reader is at has what comes before it above it.
    val list = remember(results) { results.rowOfCurrent() }.let { rememberLazyListState(max(0, it - ROWS_BEFORE)) }
    LaunchedEffect(results, results.current) {
        val row = results.rowOfCurrent()
        val shown = list.layoutInfo.visibleItemsInfo
        if (shown.isNotEmpty() && shown.none { it.index == row }) list.scrollToItem(max(0, row - ROWS_BEFORE))
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(SEARCH_RESULTS_TAG),
        state = list,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 16.dp),
    ) {
        items(results.count, key = { results[it].key }, contentType = { null }) { index ->
            val found = results[index]
            ResultRow(found, labels, isCurrent = found.key == results.current?.key) { onHit(found) }
        }
    }
}

/** The words around a match, with it in bold, and its page. */
@Composable
private fun ResultRow(found: FoundHit, labels: PageLabels, isCurrent: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ROW_CORNER))
            .background(if (isCurrent) colors.secondaryContainer else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { selected = isCurrent }
            .heightIn(min = 48.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val excerpt = found.hit.excerpt
        Text(
            text = remember(excerpt) { excerpt.withMatchInBold() },
            modifier = Modifier.weight(1f),
            // In the document's language, whatever the app's.
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
            textAlign = if (LocalLayoutDirection.current == LayoutDirection.Ltr) TextAlign.Left else TextAlign.Right,
            color = if (isCurrent) colors.onSecondaryContainer else colors.onSurface,
            maxLines = MAX_LINES,
            overflow = TextOverflow.Ellipsis,
        )
        val caption = pageCaption(found.page, labels)
        Text(
            text = pageName(found.page, labels),
            modifier = Modifier.padding(start = 16.dp).semantics { contentDescription = caption },
            style = MaterialTheme.typography.bodyMedium,
            color = if (isCurrent) colors.onSecondaryContainer else colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

internal fun SearchExcerpt.withMatchInBold() = buildAnnotatedString {
    append(text.substring(0, start))
    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(text.substring(start, end)) }
    append(text.substring(end))
}

private const val ROWS_BEFORE = 2

/** Enough for the match to be on them at any font size. */
private const val MAX_LINES = 3
private val ROW_CORNER = 24.dp
