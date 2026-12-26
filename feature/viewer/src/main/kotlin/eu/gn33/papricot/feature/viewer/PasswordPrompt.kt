// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.FilledButton
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.PrivateKeyboard
import eu.gn33.papricot.core.ui.R as UiR

/** Asks for the password of a protected document. */
@Composable
internal fun PasswordPrompt(state: ViewerUiState.NeedsPassword, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    // Deliberately not rememberTextFieldState (which is saveable): saved state can be written to disk, and
    // passwords must never be. A new prompt (after a wrong password) starts empty.
    val password = remember(state.name, state.attempt) { TextFieldState() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(state.name, state.attempt) { focus.requestFocus() }
    val submit = { if (password.text.isNotEmpty()) onSubmit(password.text.toString()) }
    Centered {
        Column(modifier = Modifier.widthIn(max = 400.dp)) {
            Text(
                text = stringResource(UiR.string.ui_password_title),
                style = MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(UiR.string.ui_password_body, state.name),
                modifier = Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // The keyboard learns nothing from a password (PLAN.md section 4.1).
            PrivateKeyboard {
                OutlinedSecureTextField(
                    state = password,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 24.dp)
                        .focusRequester(focus),
                    label = { Text(stringResource(UiR.string.ui_password_label)) },
                    supportingText = if (state.wrongPassword) {
                        { Text(stringResource(UiR.string.ui_password_wrong)) }
                    } else {
                        null
                    },
                    isError = state.wrongPassword,
                    enabled = !state.checking,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    onKeyboardAction = { submit() },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                PlainButton(onClick = onCancel, enabled = !state.checking) { Text(stringResource(R.string.viewer_cancel)) }
                FilledButton(onClick = submit, enabled = password.text.isNotEmpty() && !state.checking) {
                    Text(stringResource(UiR.string.ui_password_open))
                }
            }
        }
    }
}
