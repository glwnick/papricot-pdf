// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.DocumentAnnotationList.Progress
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PageView
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** Test tag of the list of annotations. */
const val ANNOTATIONS_TAG: String = "annotations"

/** Test tags of the filters by type and by author. */
const val ANNOTATIONS_TYPE_FILTER_TAG: String = "annotations_type_filter"
const val ANNOTATIONS_AUTHOR_FILTER_TAG: String = "annotations_author_filter"

/**
 * The annotations of [document] (docs/adr/0045-annotation-list.md), read while the panel is open, starting at the page
 * [canvas] shows; choosing one calls [onAnnotation].
 */
@Composable
internal fun rememberAnnotationsPanel(
    document: ShownDocument,
    canvas: DocumentCanvasState,
    onAnnotation: (ListedAnnotation) -> Unit,
): SidePanel {
    val currentOnAnnotation by rememberUpdatedState(onAnnotation)
    return remember(document, canvas) {
        SidePanel(R.string.viewer_annotations) { bottom, onLeave ->
            val currentOnLeave by rememberUpdatedState(onLeave)
            val list = document.contents.annotations
            val startPage = remember { canvas.currentPage }
            DisposableEffect(list) {
                list.open(startPage)
                onDispose { list.close() }
            }
            AnnotationsPanel(list, document.pageLabels, startPage, bottom) {
                currentOnLeave()
                currentOnAnnotation(it)
            }
        }
    }
}

@Composable
private fun AnnotationsPanel(
    list: DocumentAnnotationList,
    labels: PageLabels,
    startPage: Int,
    bottom: Dp,
    onRow: (ListedAnnotation) -> Unit,
) {
    val rows = list.rows
    val filter = list.filter
    val shown = remember(rows, filter) { rows.filter(filter::shows) }
    Column(Modifier.fillMaxSize()) {
        Filters(list, rows)
        val count = countText(list.progress, rows.size, shown.size, filter != AnnotationFilter())
        if (count != null) {
            Text(
                text = count,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            rows.isEmpty() && list.progress != Progress.Reading -> PanelNotice(stringResource(R.string.viewer_annotations_none), bottom)
            shown.isEmpty() && rows.isNotEmpty() -> {
                PanelNotice(stringResource(R.string.viewer_annotations_none_match), bottom = 0.dp)
                PlainButton(onClick = { list.filter = AnnotationFilter() }, modifier = Modifier.padding(start = 12.dp)) {
                    Text(stringResource(R.string.viewer_annotations_clear_filters))
                }
            }
            else -> RowList(shown, labels, startPage, bottom, onRow)
        }
    }
}

/** How many annotations there are and are shown; null while the first are looked for, for the first moment. */
@Composable
private fun countText(progress: Progress, all: Int, shown: Int, isFiltered: Boolean): String? {
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(DocumentSearch.PROGRESS_MS)
        isLong = true
    }
    return when {
        progress == Progress.Reading && all == 0 -> if (isLong) stringResource(R.string.viewer_annotations_looking) else null
        progress == Progress.Done && all == 0 -> null
        isFiltered -> pluralStringResource(R.plurals.viewer_annotations_shown, all, shown, all)
        progress == Progress.Reading -> pluralStringResource(R.plurals.viewer_annotations_so_far, all, all)
        progress == Progress.TooMany -> pluralStringResource(R.plurals.viewer_annotations_first, all, all)
        else -> pluralStringResource(R.plurals.viewer_annotations_count, all, all)
    }
}

@Composable
private fun PanelNotice(text: String, bottom: Dp) {
    Text(
        text = text,
        modifier = Modifier
            .padding(start = 24.dp, top = 8.dp, end = 24.dp, bottom = bottom + 24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RowList(rows: List<ListedAnnotation>, labels: PageLabels, startPage: Int, bottom: Dp, onRow: (ListedAnnotation) -> Unit) {
    // At the first row of the page the reader is on, or after it, as rows are read, before them too, until the reader
    // scrolls the list.
    val state = rememberLazyListState(rows.indexOfFirst { it.page >= startPage }.coerceAtLeast(0))
    var hasScrolled by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        state.interactionSource.interactions.first { it is DragInteraction.Start }
        hasScrolled = true
    }
    LaunchedEffect(rows, hasScrolled) {
        val first = rows.indexOfFirst { it.page >= startPage }
        if (!hasScrolled && first >= 0 && state.firstVisibleItemIndex != first) state.scrollToItem(first)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(ANNOTATIONS_TAG),
        state = state,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 16.dp),
    ) {
        items(rows, key = { it.key }) { row -> AnnotationRow(row, labels) { onRow(row) } }
    }
}

/** An annotation's color, its text, its type and author (with replies and status for a note), and its page. */
@Composable
private fun AnnotationRow(row: ListedAnnotation, labels: PageLabels, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val kind = stringResource(kindName(row.kind))
    val title = row.text.ifEmpty { kind }
    val details = listOfNotNull(
        kind.takeIf { row.text.isNotEmpty() },
        row.author.ifEmpty { null },
        if (row.replies > 0) pluralStringResource(R.plurals.viewer_note_replies, row.replies, row.replies) else null,
        row.state?.let { stringResource(stateName(it)) },
    ).joinToString(stringResource(R.string.viewer_annotations_separator))
    val start = if (LocalLayoutDirection.current == LayoutDirection.Ltr) TextAlign.Left else TextAlign.Right
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ROW_CORNER))
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = ROW_HEIGHT)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Swatch(row.color, row.fill)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(
                text = title,
                // In the document's language, whatever the app's.
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                textAlign = start,
                color = colors.onSurface,
                maxLines = MAX_TEXT_LINES,
                overflow = TextOverflow.Ellipsis,
            )
            if (details.isNotEmpty()) {
                Text(
                    text = details,
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    textAlign = start,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val caption = pageCaption(row.page, labels)
        Text(
            text = pageName(row.page, labels),
            modifier = Modifier.padding(start = 16.dp).semantics { contentDescription = caption },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/**
 * A dot of [color], or for a shape or text box filled with [fill], a dot of that in a ring of [color], as it is drawn;
 * an empty ring for an annotation that has no color.
 */
@Composable
private fun Swatch(color: Int?, fill: Int?) {
    val outline = MaterialTheme.colorScheme.outline
    val drawn = color?.let(::opaque)
    val (inside, ring) = if (fill != null) opaque(fill) to (drawn ?: outline) else (drawn ?: Color.Transparent) to outline
    Box(
        Modifier
            .size(SWATCH_SIZE)
            .clip(CircleShape)
            .background(inside)
            .border(if (fill != null && color != null) FILLED_RING else 1.dp, ring, CircleShape),
    )
}

private fun opaque(rgb: Int) = Color(0xFF000000.toInt() or rgb)

/** What annotations of [kind] are called in the list. */
@StringRes
internal fun kindName(kind: AnnotationKind): Int = KIND_NAMES.getValue(kind)

private val KIND_NAMES = mapOf(
    AnnotationKind.Text to R.string.viewer_kind_note,
    AnnotationKind.FreeText to R.string.viewer_kind_text_box,
    AnnotationKind.Line to R.string.viewer_kind_line,
    AnnotationKind.Square to R.string.viewer_kind_rectangle,
    AnnotationKind.Circle to R.string.viewer_kind_ellipse,
    AnnotationKind.Polygon to R.string.viewer_kind_polygon,
    AnnotationKind.PolyLine to R.string.viewer_kind_polyline,
    AnnotationKind.Highlight to R.string.viewer_kind_highlight,
    AnnotationKind.Underline to R.string.viewer_kind_underline,
    AnnotationKind.Squiggly to R.string.viewer_kind_squiggly,
    AnnotationKind.StrikeOut to R.string.viewer_kind_strikeout,
    AnnotationKind.Stamp to R.string.viewer_kind_stamp,
    AnnotationKind.Caret to R.string.viewer_kind_caret,
    AnnotationKind.Ink to R.string.viewer_kind_ink,
    AnnotationKind.Redact to R.string.viewer_kind_redact,
    AnnotationKind.PageText to R.string.viewer_kind_page_text,
    AnnotationKind.FileAttachment to R.string.viewer_kind_attachment,
    AnnotationKind.Other to R.string.viewer_kind_other,
)

/**
 * Brings the annotation of a row into view in [document] by [goTo] and marks it there for a moment
 * (docs/adr/0045-annotation-list.md).
 */
internal fun goingTo(document: ShownDocument, goTo: (page: Int, view: PageView) -> Unit): (ListedAnnotation) -> Unit = { row ->
    goTo(row.page, PageView.Around(row.bounds))
    document.contents.annotations.mark(row)
}

/** Enough for a note's text to say what it is about at any font size. */
private const val MAX_TEXT_LINES = 3
private val ROW_HEIGHT = 56.dp
private val ROW_CORNER = 28.dp
private val SWATCH_SIZE = 20.dp
private val FILLED_RING = 3.dp
