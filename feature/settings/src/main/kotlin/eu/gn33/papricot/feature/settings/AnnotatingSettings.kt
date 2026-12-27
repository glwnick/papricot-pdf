// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.SwitchRow
import eu.gn33.papricot.core.ui.sectionHeading

/** Test tag of the author name's field. */
internal const val AUTHOR_FIELD_TAG: String = "author_field"

/**
 * Annotating (docs/adr/0038-annotate-mode.md): drawing with a stylus only, and the author name of new annotations, which
 * [nameAuthor] asks for.
 */
internal fun LazyListScope.annotating(state: SettingsUiState, actions: SettingsActions, nameAuthor: () -> Unit, showFonts: () -> Unit) {
    sectionHeading(R.string.settings_annotating)
    item(key = "stylus") {
        SwitchRow(
            stringResource(R.string.settings_stylus_only),
            stringResource(R.string.settings_stylus_only_summary),
            state.annotating.stylusOnly,
            actions.annotating.setStylusOnly,
        )
    }
    item(key = "author") {
        val author = state.annotating.author
        LinkRow(stringResource(R.string.settings_author), author.ifEmpty { stringResource(R.string.settings_author_none) }, nameAuthor)
    }
    item(key = "fonts") {
        LinkRow(stringResource(R.string.settings_fonts), stringResource(R.string.settings_fonts_summary), showFonts)
    }
}

/** What the user can change in the annotating section. */
internal class AnnotatingActions(val setStylusOnly: (Boolean) -> Unit = {}, val setAuthor: (String) -> Unit = {})

/** Asks for the author [name] of new annotations, blank for none; [onSave] keeps what the reader typed. */
@Composable
internal fun AuthorDialog(name: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    val input = rememberTextFieldState(name, TextRange(0, name.length))
    val focus = remember { FocusRequester() }
    // A focus request before the dialog's field is placed is lost (no keyboard), so it asks once the field is placed.
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed) { if (placed) focus.requestFocus() }
    val save = { onSave(input.text.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_author)) },
        text = {
            OutlinedTextField(
                state = input,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .onPlaced { placed = true }
                    .testTag(AUTHOR_FIELD_TAG),
                label = { Text(stringResource(R.string.settings_author_label)) },
                supportingText = { Text(stringResource(R.string.settings_author_help)) },
                inputTransformation = AuthorLength,
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                onKeyboardAction = { save() },
            )
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
                PlainButton(onClick = save) { Text(stringResource(R.string.settings_author_save)) }
            }
        },
    )
}

/** Cuts a name at [Annotating.MAX_AUTHOR] characters, never in the middle of one ([Annotating.cut]). */
private object AuthorLength : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (length > Annotating.MAX_AUTHOR) {
            val kept = Annotating.cut(asCharSequence().toString())
            replace(kept.length, length, "")
        }
    }
}
