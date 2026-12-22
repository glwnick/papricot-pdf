// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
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
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.pageCaption
import eu.gn33.papricot.feature.viewer.canvas.pageName
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import eu.gn33.papricot.core.ui.R as UiR

/** Test tags of the list of a form's fields, and of the filter to the ones still to be filled in. */
internal const val FIELD_LIST_TAG: String = "field_list"
internal const val FIELD_LIST_MISSING_TAG: String = "field_list_missing"

/**
 * The fields of [document]'s form (docs/adr/0052-field-navigation.md), read while the panel is open, starting at the page
 * [canvas] shows; choosing one goes to it as [tour] does.
 */
@Composable
internal fun rememberFieldListPanel(document: ShownDocument, canvas: DocumentCanvasState, tour: FieldTour): SidePanel {
    val currentTour by rememberUpdatedState(tour)
    return remember(document, canvas) {
        SidePanel(R.string.viewer_fields) { bottom, onLeave ->
            val currentOnLeave by rememberUpdatedState(onLeave)
            val list = document.contents.fieldList
            val startPage = remember { canvas.currentPage }
            DisposableEffect(list) {
                list.open(startPage)
                onDispose { list.close() }
            }
            FieldListPanel(list, document.pageLabels, startPage, bottom) {
                currentOnLeave()
                currentTour.goTo(it.page, it.id)
            }
        }
    }
}

@Composable
private fun FieldListPanel(list: DocumentFieldList, labels: PageLabels, startPage: Int, bottom: Dp, onRow: (ListedField) -> Unit) {
    val rows = list.rows
    val missing = remember(rows) { rows.filter { it.isMissing } }
    Column(Modifier.fillMaxSize()) {
        if (rows.any { it.isRequired }) MissingFilter(list, missing.size)
        when {
            rows.isEmpty() && list.isRead -> Notice(stringResource(R.string.viewer_fields_none))
            rows.isEmpty() -> Looking()
            list.onlyMissing && missing.isEmpty() ->
                if (list.isRead) Notice(stringResource(R.string.viewer_fields_none_missing)) else Looking()
            else -> RowList(if (list.onlyMissing) missing else rows, labels, startPage, bottom, onRow)
        }
    }
}

/** Shows only the required fields without a value, of which there are [count] so far. */
@Composable
private fun MissingFilter(list: DocumentFieldList, count: Int) {
    FilterChip(
        selected = list.onlyMissing,
        onClick = { list.onlyMissing = !list.onlyMissing },
        label = { Text(stringResource(R.string.viewer_fields_missing, count), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp).testTag(FIELD_LIST_MISSING_TAG),
        leadingIcon = if (list.onlyMissing) {
            { BitmapIcon(UiR.drawable.ic_check_24, contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) }
        } else {
            null
        },
    )
}

/** Says that the fields are looked for, once that takes longer than a moment. */
@Composable
private fun Looking() {
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(DocumentSearch.PROGRESS_MS)
        isLong = true
    }
    if (isLong) Notice(stringResource(R.string.viewer_fields_looking))
}

@Composable
private fun Notice(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .padding(start = 24.dp, top = 8.dp, end = 24.dp, bottom = 24.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun RowList(rows: List<ListedField>, labels: PageLabels, startPage: Int, bottom: Dp, onRow: (ListedField) -> Unit) {
    // At the first field of the page the reader is on, or after it, as rows are read before it too, until they scroll.
    val first = rows.indexOfFirst { it.page >= startPage }.coerceAtLeast(0)
    val state = rememberLazyListState(first)
    var hasScrolled by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        state.interactionSource.interactions.first { it is DragInteraction.Start }
        hasScrolled = true
    }
    LaunchedEffect(first, hasScrolled) {
        if (!hasScrolled && state.firstVisibleItemIndex != first) state.scrollToItem(first)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag(FIELD_LIST_TAG),
        state = state,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = bottom + 16.dp),
    ) {
        items(rows, key = { it.key }) { row -> FieldRow(row, labels) { onRow(row) } }
    }
}

/** A field's name, what it holds or that it still has to be filled in, and its page. */
@Composable
private fun FieldRow(row: ListedField, labels: PageLabels, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val resources = LocalResources.current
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
        Column(Modifier.weight(1f)) {
            Text(
                text = FieldSpeech.nameOf(row, resources),
                // In the form's language, whatever the app's.
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                textAlign = start,
                color = colors.onSurface,
                maxLines = MAX_NAME_LINES,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stateText(row, resources),
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                textAlign = start,
                color = if (row.isMissing) colors.primary else colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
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

/** What the field of [row] holds, in words where it is no text. */
private fun stateText(row: ListedField, resources: Resources): String = when {
    row.isMissing -> resources.getString(R.string.viewer_fields_required_empty)
    row.isPassword && row.isFilled -> resources.getString(R.string.viewer_fill_password_filled)
    row.kind == FieldKind.Checkbox -> resources.getString(if (row.isFilled) R.string.viewer_fields_on else R.string.viewer_fields_off)
    row.kind == FieldKind.RadioButton ->
        resources.getString(if (row.isFilled) R.string.viewer_fields_chosen else R.string.viewer_fields_not_chosen)
    else -> row.holds.ifEmpty { resources.getString(R.string.viewer_fill_empty) }
}

private val ROW_HEIGHT = 56.dp
private val ROW_CORNER = 28.dp
private const val MAX_NAME_LINES = 2
