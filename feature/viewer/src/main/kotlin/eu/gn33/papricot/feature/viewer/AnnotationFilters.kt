// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.BitmapIcon
import java.text.Collator
import eu.gn33.papricot.core.ui.R as UiR

/** The filters by type and by author, each only when there is a choice to make. */
@Composable
internal fun Filters(list: DocumentAnnotationList, rows: List<ListedAnnotation>) {
    val filter = list.filter
    val kinds = remember(rows) { rows.groupingBy { it.kind }.eachCount() }
    val collator = remember { Collator.getInstance() }
    // In the order of the reader's language, those without an author last.
    val authors = remember(
        rows
    ) { rows.groupingBy { it.author }.eachCount().toSortedMap(compareBy<String> { it.isEmpty() }.then(collator)) }
    val hasKinds = kinds.size > 1 || filter.kind != null
    val hasAuthors = authors.size > 1 || filter.author != null
    if (!hasKinds && !hasAuthors) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (hasKinds) {
            val names = kinds.keys.associateWith { stringResource(kindName(it)) }
            FilterMenu(
                label = filter.kind?.let(names::getValue) ?: stringResource(R.string.viewer_annotations_type),
                all = stringResource(R.string.viewer_annotations_all_types),
                choices = kinds.map { (kind, count) ->
                    Choice(
                        kind,
                        names.getValue(kind),
                        count
                    )
                }.sortedWith(compareBy(collator) { it.name }),
                chosen = filter.kind,
                tag = ANNOTATIONS_TYPE_FILTER_TAG,
            ) { list.filter = filter.copy(kind = it) }
        }
        if (hasAuthors) {
            val noAuthor = stringResource(R.string.viewer_annotations_no_author)
            FilterMenu(
                label = filter.author?.ifEmpty { noAuthor } ?: stringResource(R.string.viewer_annotations_author),
                all = stringResource(R.string.viewer_annotations_all_authors),
                choices = authors.map { (author, count) -> Choice(author, author.ifEmpty { noAuthor }, count) },
                chosen = filter.author,
                tag = ANNOTATIONS_AUTHOR_FILTER_TAG,
            ) { list.filter = filter.copy(author = it) }
        }
    }
}

/** One value to filter by, named [name], which [count] annotations have. */
private class Choice<T>(val value: T, val name: String, val count: Int)

/** A chip named [label] that opens a menu of [choices] and [all], with [chosen] checked. */
@Composable
private fun <T : Any> FilterMenu(label: String, all: String, choices: List<Choice<T>>, chosen: T?, tag: String, onChoose: (T?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = chosen != null,
            onClick = { expanded = true },
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            modifier = Modifier.testTag(tag),
            leadingIcon = if (chosen == null) {
                null
            } else {
                { BitmapIcon(UiR.drawable.ic_check_24, contentDescription = null, Modifier.size(FilterChipDefaults.IconSize)) }
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val choose = { value: T? ->
                expanded = false
                onChoose(value)
            }
            MenuChoice(all, count = null, isChosen = chosen == null) { choose(null) }
            for (choice in choices) MenuChoice(choice.name, choice.count, isChosen = choice.value == chosen) { choose(choice.value) }
        }
    }
}

@Composable
private fun MenuChoice(name: String, count: Int?, isChosen: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(name, style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content)) },
        onClick = onClick,
        leadingIcon = {
            // Every item keeps the room, so the names start in one line.
            Box(Modifier.size(24.dp)) {
                if (isChosen) BitmapIcon(UiR.drawable.ic_check_24, contentDescription = null)
            }
        },
        trailingIcon = count?.let { { Text(it.toString(), style = MaterialTheme.typography.bodyMedium) } },
        modifier = Modifier.semantics { selected = isChosen },
    )
}
