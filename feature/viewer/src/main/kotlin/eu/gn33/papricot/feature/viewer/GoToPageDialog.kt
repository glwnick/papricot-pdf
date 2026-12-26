// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.feature.viewer.canvas.pageCaption

/** Test tag of the field in the "Go to page" dialog. */
internal const val GO_TO_PAGE_FIELD_TAG: String = "go_to_page_field"

/**
 * Asks for a page and hands its index to [onGo]: a page number from 1, or in a document with its own [labels] ("iv",
 * "A-3"), one of those, which win where they look like numbers. Below the field it says where the input goes, or that
 * no page has it, as it is typed.
 */
@Composable
internal fun GoToPageDialog(labels: PageLabels, onGo: (page: Int) -> Unit, onDismiss: () -> Unit) {
    // Saveable, so it survives rotation; a page number is nothing private.
    val input = rememberTextFieldState()
    val text = input.text.toString().trim()
    val target = pageNamedBy(text, labels)
    val focus = remember { FocusRequester() }
    // The dialog's content is attached a frame or so after it is composed, and a request before that is lost (the
    // keyboard would not come up), so the field asks once it has been placed.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed) { if (placed) focus.requestFocus() }
    val go: () -> Unit = { target?.let { onGo(it.value) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_go_to_page)) },
        text = {
            OutlinedTextField(
                state = input,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .onPlaced { placed = true }
                    .testTag(GO_TO_PAGE_FIELD_TAG),
                label = {
                    Text(
                        stringResource(
                            if (labels.arePageNumbers) R.string.viewer_go_to_page_number else R.string.viewer_go_to_page_number_or_label,
                        ),
                    )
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
                    // Labels can have letters; page numbers alone get the number pad.
                    keyboardType = if (labels.arePageNumbers) KeyboardType.Number else KeyboardType.Text,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Go,
                ),
                onKeyboardAction = { go() },
            )
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = { go() }, enabled = target != null) { Text(stringResource(R.string.viewer_go)) }
            }
        },
    )
}

/**
 * The page [text] names: the first page with that label (exactly, then ignoring case), else the page with that number;
 * null if it names none. In a document whose labels are its page numbers, both are the same.
 */
internal fun pageNamedBy(text: String, labels: PageLabels): PageIndex? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val number = trimmed.toIntOrNull()?.takeIf { it in 1..labels.pageCount }
    return labels.pageLabeled(trimmed) ?: number?.let { PageIndex(it - 1) }
}

/** What [pageNamedBy] knows [page] by: its label, or else its number; empty if both are another page's label too. */
internal fun nameOf(page: PageIndex, labels: PageLabels): String =
    listOf(labels.label(page), "${page.value + 1}").firstOrNull { pageNamedBy(it, labels) == page }.orEmpty()
