// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton

/**
 * Asks where [count] pages go: before or after a page, named as in "Go to page" ([pageNamedBy]). [onMove] gets the page
 * they go before, or the number of pages for the end.
 */
@Composable
internal fun MovePagesDialog(count: Int, labels: PageLabels, onMove: (before: Int) -> Unit, onDismiss: () -> Unit) {
    val place = rememberPagePlace(labels)
    val focus = remember { FocusRequester() }
    // As in "Go to page": a request before the field is placed is lost.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed) { if (placed) focus.requestFocus() }
    val move: () -> Unit = { place.before?.let(onMove) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.viewer_pages_move_title, count, count)) },
        text = {
            // The keyboard leaves little room for it on a small screen.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PagePlaceChoice(place, labels, Modifier.focusRequester(focus).onPlaced { placed = true }, move)
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = move, enabled = place.before != null) { Text(stringResource(R.string.viewer_pages_move)) }
            }
        },
    )
}
