// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.feature.viewer.canvas.pageCaption

/** Where pages go: [after] or before the page that [input] names as in "Go to page" ([pageNamedBy]), of a document with [labels]. */
@Stable
internal class PagePlace(val input: TextFieldState, private val labels: PageLabels, after: MutableState<Boolean>) {
    var after: Boolean by after

    val text: String get() = input.text.toString().trim()

    /** The page named; null if there is none. */
    val page: Int? get() = pageNamedBy(text, labels)?.value

    /** The page they go before, or the number of pages for the end; null while no page is named. */
    val before: Int? get() = page?.let { if (after) it + 1 else it }
}

/** Where pages go in a document with [labels], at first [after] or before the page in [first], if one is given. Survives rotation. */
@Composable
internal fun rememberPagePlace(labels: PageLabels, first: String = "", after: Boolean = false): PagePlace {
    val input = rememberTextFieldState(first)
    val isAfter = rememberSaveable { mutableStateOf(after) }
    return remember(input, labels, isAfter) { PagePlace(input, labels, isAfter) }
}

/** Asks for the [place] in a document with [labels]; the keyboard's Done runs [onDone]. The page's field takes the [modifier]. */
@Composable
internal fun PagePlaceChoice(place: PagePlace, labels: PageLabels, modifier: Modifier = Modifier, onDone: () -> Unit) {
    Column(Modifier.selectableGroup()) {
        RadioChoice(stringResource(R.string.viewer_pages_before), chosen = !place.after) { place.after = false }
        RadioChoice(stringResource(R.string.viewer_pages_after), chosen = place.after) { place.after = true }
    }
    val target = place.page
    OutlinedTextField(
        state = place.input,
        modifier = modifier.padding(top = 8.dp).fillMaxWidth().testTag(PAGE_PLACE_FIELD_TAG),
        label = {
            val numbers = labels.arePageNumbers
            Text(stringResource(if (numbers) R.string.viewer_go_to_page_number else R.string.viewer_go_to_page_number_or_label))
        },
        supportingText = {
            Text(
                when {
                    place.text.isEmpty() -> stringResource(R.string.viewer_go_to_page_range, labels.pageCount)
                    target != null -> pageCaption(target, labels)
                    else -> stringResource(R.string.viewer_go_to_page_none, labels.pageCount)
                },
            )
        },
        isError = place.text.isNotEmpty() && target == null,
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (labels.arePageNumbers) KeyboardType.Number else KeyboardType.Text,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { onDone() },
    )
}

/** One of several choices, of which [chosen] says whether it is the one, across the whole width of a dialog. */
@Composable
internal fun RadioChoice(label: String, chosen: Boolean, onChoose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(chosen, role = Role.RadioButton, onClick = onChoose),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(chosen, onClick = null)
        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

/** Test tag of the page number in the dialogs that ask where pages go. */
internal const val PAGE_PLACE_FIELD_TAG: String = "page_place_field"
