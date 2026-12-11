// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.home

import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import eu.gn33.papricot.core.storage.RecentDocument
import kotlinx.coroutines.flow.dropWhile
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The recent documents matching the search, favorites first under their own heading (ADR 0017). [contentPadding] is
 * the room of the bars and the action button, so the last row can scroll clear of them.
 */
@Composable
internal fun RecentList(state: HomeUiState.Ready, actions: HomeActions, contentPadding: PaddingValues) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val margin = if (maxWidth >= MEDIUM_WIDTH) 24.dp else 16.dp
        val now = remember(state) { System.currentTimeMillis() }
        LazyColumn(
            // Rows keep to a reading width on wide screens (docs/design.md section 2.2).
            modifier = Modifier.widthIn(max = READING_WIDTH),
            contentPadding = contentPadding,
        ) {
            item(key = SEARCH_KEY) { SearchField(state.query, actions.search, margin) }
            val rows = Rows(margin, now, actions.recents)
            val headed = state.favorites.isNotEmpty()
            if (headed) section(R.string.home_favorites, FAVORITES_KEY, state.favorites, rows)
            if (state.others.isNotEmpty()) section(if (headed) R.string.home_recent else null, RECENT_KEY, state.others, rows)
            if (state.favorites.isEmpty() && state.others.isEmpty()) item(key = NO_MATCH_KEY) { NoMatch(state.query, margin) }
        }
    }
}

/** What every row needs: the screen's [margin], the time [now] to say when documents were opened, and [actions]. */
private class Rows(val margin: Dp, val now: Long, val actions: RecentActions)

private fun LazyListScope.section(heading: Int?, key: String, documents: List<RecentDocument>, rows: Rows) {
    if (heading != null) item(key = key) { SectionHeading(stringResource(heading), rows.margin) }
    items(documents, key = { it.uri }) { RecentRow(it, rows) }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, margin: Dp) {
    val focus = LocalFocusManager.current
    // The field owns its text: [query] comes back with the filtered list, after the next letters may have been typed.
    val text = remember { TextFieldState(query) }
    val currentOnQueryChange by rememberUpdatedState(onQueryChange)
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.dropWhile { it == query }.collect { currentOnQueryChange(it) } }
    // Material's search bar look: a filled pill without an underline.
    val container = MaterialTheme.colorScheme.surfaceContainerHigh
    TextField(
        state = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = margin, end = margin, top = 8.dp, bottom = 8.dp),
        placeholder = { Text(stringResource(R.string.home_search)) },
        lineLimits = TextFieldLineLimits.SingleLine,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = container,
            unfocusedContainerColor = container,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = { focus.clearFocus() },
    )
}

@Composable
private fun SectionHeading(text: String, margin: Dp) {
    Text(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = margin, end = margin, top = 16.dp, bottom = 8.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun NoMatch(query: String, margin: Dp) {
    Text(
        text = stringResource(R.string.home_no_match, query.trim()),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = margin, vertical = 16.dp),
        style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** One recent document: its first page, its name and when it was opened; a tap opens it, its button has the rest. */
@Composable
private fun RecentRow(document: RecentDocument, rows: Rows) {
    val margin = rows.margin
    val actions = rows.actions
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .clickable { actions.open(document) }
            // The menu button's 48 dp target has 12 dp around its icon: the icon ends at the margin.
            .padding(start = margin, end = margin - 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Thumbnail(document, actions.thumbnail)
        Column(Modifier.weight(1f)) {
            Text(
                text = document.displayName,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = openedAt(document.lastOpenedAt, rows.now) ?: stringResource(R.string.home_opened_just_now),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RowMenu(document, actions)
    }
}

@Composable
private fun RowMenu(document: RecentDocument, actions: RecentActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButtonWithTooltip(UiR.drawable.ic_more_vert_24, stringResource(R.string.home_document_options, document.displayName)) {
            expanded = true
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val favoriteLabel = if (document.favorite) R.string.home_remove_favorite else R.string.home_add_favorite
            DropdownMenuItem(text = { Text(stringResource(favoriteLabel)) }, onClick = {
                expanded = false
                actions.setFavorite(document, !document.favorite)
            })
            DropdownMenuItem(text = { Text(stringResource(R.string.home_remove_recent)) }, onClick = {
                expanded = false
                actions.remove(document)
            })
        }
    }
}

/**
 * Page 1 of [document], fitted into a square, with a hairline around it rather than over its pixels (docs/design.md
 * section 3.3); blank paper until it is decoded, or when there is none.
 */
@Composable
private fun Thumbnail(document: RecentDocument, load: suspend (RecentDocument) -> java.io.File?) {
    val key = ThumbnailImages.Key(document.uri, document.lastOpenedAt)
    val image by produceState(ThumbnailImages.cached(key), key) {
        if (value != null) return@produceState
        // After the frame that shows the row, so decoding never delays home's first frame.
        withFrameNanos { }
        value = load(document)?.let { ThumbnailImages.decode(key, it) }
    }
    Box(Modifier.size(THUMBNAIL_SLOT), contentAlignment = Alignment.Center) {
        val (width, height) = image.fitted()
        Box(
            Modifier
                .size(width + HAIRLINE * 2, height + HAIRLINE * 2)
                .background(MaterialTheme.colorScheme.outlineVariant)
                .padding(HAIRLINE)
                // Paper is white in both themes, like the pages themselves (docs/design.md section 3.3).
                .background(Color.White),
        ) {
            image?.let { Image(it, contentDescription = null, modifier = Modifier.size(width, height), contentScale = ContentScale.Fit) }
        }
    }
}

/** The size [this] image (or, without one, a portrait page) takes in the slot, inside its hairline. */
private fun ImageBitmap?.fitted(): Pair<Dp, Dp> {
    val inner = THUMBNAIL_SLOT - HAIRLINE * 2
    val aspect = if (this == null || height == 0) PORTRAIT_ASPECT else width.toFloat() / height
    return if (aspect <= 1f) Pair(min(inner, inner * aspect), inner) else Pair(inner, inner / aspect)
}

/** "5 minutes ago", "Yesterday", "12 Nov", in the user's language; null within the last minute ("Just now"). */
private fun openedAt(time: Long, now: Long): String? {
    if (now - time in 0 until DateUtils.MINUTE_IN_MILLIS) return null
    return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_MONTH).toString()
}

private val MEDIUM_WIDTH = 600.dp
private val READING_WIDTH = 840.dp
private val ROW_HEIGHT = 72.dp
private val THUMBNAIL_SLOT = 56.dp
private val HAIRLINE = 1.dp

/** A4's width to height, for paper before its thumbnail arrives. */
private const val PORTRAIT_ASPECT = 0.707f

private const val SEARCH_KEY = "search"
private const val FAVORITES_KEY = "favorites"
private const val RECENT_KEY = "recent"
private const val NO_MATCH_KEY = "no-match"
