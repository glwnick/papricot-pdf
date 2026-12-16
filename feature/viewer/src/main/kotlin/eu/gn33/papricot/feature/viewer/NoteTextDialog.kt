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
import androidx.compose.ui.text.input.KeyboardCapitalization
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton

/** Test tag of the field a note's text is written in. */
internal const val NOTE_FIELD_TAG: String = "note_field"

/** The dialog writing the text of the note annotate mode's note tool placed, while it is placed. */
@Composable
internal fun NewNoteDialog(notes: AnnotateNotes) {
    if (notes.draft == null) return
    NoteTextDialog(
        title = R.string.viewer_note_new_title,
        start = "",
        save = R.string.viewer_note_add,
        onSave = notes::add,
        onDismiss = notes::cancel,
    )
}

/** Asks for the text of a note or reply, starting from [start]; [save] names the button that keeps it, once there is some. */
@Composable
internal fun NoteTextDialog(title: Int, start: String, save: Int, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val input = rememberTextFieldState(start)
    val focus = remember { FocusRequester() }
    // A focus request before the dialog's field is placed is lost (no keyboard), so it asks once the field is placed.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed) { if (placed) focus.requestFocus() }
    val text = input.text.toString()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                state = input,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .onPlaced { placed = true }
                    .testTag(NOTE_FIELD_TAG),
                label = { Text(stringResource(R.string.viewer_note_text)) },
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text(stringResource(save)) }
            }
        },
    )
}
