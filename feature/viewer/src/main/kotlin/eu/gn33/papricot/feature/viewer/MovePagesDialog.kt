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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.canvas.pageCaption

/** Test tag of the page number in the dialog that moves pages. */
internal const val MOVE_PAGES_FIELD_TAG: String = "move_pages_field"

/**
 * Asks where [count] pages go: before or after a page, named as in "Go to page" ([pageNamedBy]). [onMove] gets the page
 * they go before, or the number of pages for the end.
 */
@Composable
internal fun MovePagesDialog(count: Int, labels: PageLabels, onMove: (before: Int) -> Unit, onDismiss: () -> Unit) {
    val input = rememberTextFieldState()
    var after by rememberSaveable { mutableStateOf(false) }
    val text = input.text.toString().trim()
    val target = pageNamedBy(text, labels)
    val focus = remember { FocusRequester() }
    // As in "Go to page": a request before the field is placed is lost.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed) { if (placed) focus.requestFocus() }
    val move: () -> Unit = { target?.let { onMove(if (after) it.value + 1 else it.value) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.viewer_pages_move_title, count, count)) },
        text = {
            Column {
                Column(Modifier.selectableGroup()) {
                    WhereChoice(stringResource(R.string.viewer_pages_before), chosen = !after) { after = false }
                    WhereChoice(stringResource(R.string.viewer_pages_after), chosen = after) { after = true }
                }
                OutlinedTextField(
                    state = input,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .onPlaced { placed = true }
                        .testTag(MOVE_PAGES_FIELD_TAG),
                    label = {
                        val numbers = labels.arePageNumbers
                        Text(stringResource(if (numbers) R.string.viewer_go_to_page_number else R.string.viewer_go_to_page_number_or_label))
                    },
                    supportingText = {
                        Text(
                            when {
                                text.isEmpty() -> stringResource(R.string.viewer_go_to_page_range, labels.pageCount)
                                target != null -> pageCaption(target.value, labels)
                                else -> stringResource(R.string.viewer_go_to_page_none, labels.pageCount)
                            },
                        )
                    },
                    isError = text.isNotEmpty() && target == null,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (labels.arePageNumbers) KeyboardType.Number else KeyboardType.Text,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    onKeyboardAction = { move() },
                )
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = move, enabled = target != null) { Text(stringResource(R.string.viewer_pages_move)) }
            }
        },
    )
}

@Composable
private fun WhereChoice(label: String, chosen: Boolean, onChoose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(chosen, role = Role.RadioButton, onClick = onChoose),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(chosen, onClick = null)
        Text(label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
