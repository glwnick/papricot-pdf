// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.feature.viewer.SearchResults.Progress
import eu.gn33.papricot.feature.viewer.canvas.pageName

/** Test tag of what the search found and the buttons to go through it. */
internal const val SEARCH_RESULTS_BAR_TAG: String = "search_results_bar"

/** At the bottom, above the keyboard: what the search has found, the list of it ([onList]), and going through it. */
@Composable
internal fun BoxScope.SearchResultsBar(mode: SearchMode, labels: PageLabels, onList: () -> Unit) {
    val results = mode.search.results?.takeIf { mode.isOpen } ?: return
    val showList = {
        mode.leaveField()
        onList()
    }
    Surface(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(
                ViewerBars.insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom).union(WindowInsets.ime),
            )
            .padding(SearchResultsBar.MARGIN)
            .testTag(SEARCH_RESULTS_BAR_TAG),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(DividerDefaults.Thickness, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = SearchResultsBar.HEIGHT)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val hasSome = results.count > 0
            if (hasSome) BarButton(R.drawable.ic_results_24, stringResource(R.string.viewer_search_results), showList)
            Count(results, labels, Modifier.weight(1f, fill = false))
            if (hasSome) {
                BarButton(
                    R.drawable.ic_previous_24,
                    stringResource(R.string.viewer_search_previous),
                    onClick = { mode.goOn(forward = false) },
                    enabled = mode.search.step(forward = false) != null,
                )
                BarButton(
                    R.drawable.ic_next_24,
                    stringResource(R.string.viewer_search_next),
                    onClick = { mode.goOn(forward = true) },
                    enabled = mode.search.step(forward = true) != null,
                )
            }
        }
    }
}

/** Where the reader is among the matches; TalkBack hears what the match says as well. */
@Composable
private fun Count(results: SearchResults, labels: PageLabels, modifier: Modifier) {
    val text = results.countText()
    val current = results.current
    val spoken = when {
        current == null -> text
        // Without the count, which would be read again each time another page is done.
        results.progress == Progress.Searching ->
            stringResource(R.string.viewer_search_spoken_running, pageName(current.page, labels), current.hit.excerpt.text)
        else -> stringResource(R.string.viewer_search_spoken, text, pageName(current.page, labels), current.hit.excerpt.text)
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
        // It starts with a number, which says nothing about its direction.
        style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Content),
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
    )
}

/** How many matches there are, and which one the reader is at. */
@Composable
internal fun SearchResults.countText(): String {
    val index = currentIndex
    return when {
        count == 0 -> stringResource(if (progress == Progress.Searching) R.string.viewer_search_running else R.string.viewer_search_none)
        index == null -> pluralStringResource(R.plurals.viewer_search_found, count, count)
        progress == Progress.Searching -> stringResource(R.string.viewer_search_count_running, index + 1, count)
        progress == Progress.TooMany -> stringResource(R.string.viewer_search_count_more, index + 1, count)
        else -> stringResource(R.string.viewer_search_count, index + 1, count)
    }
}

/** Its measures, for the room the document keeps for it. */
internal object SearchResultsBar {
    val HEIGHT = 56.dp
    val MARGIN = 16.dp
}
