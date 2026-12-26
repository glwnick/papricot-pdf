// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedSecureTextField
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/**
 * Asks for the password of the document [name], one of several files or not the one shown. [attempt] counts those tried
 * before, which were wrong; none can be given while one is [checking].
 */
@Composable
fun PasswordDialog(name: String, attempt: Int, checking: Boolean, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
    val isWrong = attempt > 0
    // Not saved, as saved state can be written to disk, and passwords must never be.
    val password = remember(name, attempt) { TextFieldState() }
    val focus = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed, name, attempt) { if (placed) focus.requestFocus() }
    val submit = { if (password.text.isNotEmpty()) onSubmit(password.text.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ui_password_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.ui_password_body, name))
                PrivateKeyboard {
                    OutlinedSecureTextField(
                        state = password,
                        modifier = Modifier.fillMaxWidth().padding(top = 16.dp).focusRequester(focus).onPlaced { placed = true },
                        label = { Text(stringResource(R.string.ui_password_label)) },
                        supportingText = if (isWrong) {
                            { Text(stringResource(R.string.ui_password_wrong)) }
                        } else {
                            null
                        },
                        isError = isWrong,
                        enabled = !checking,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        onKeyboardAction = { submit() },
                    )
                }
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) }
                PlainButton(onClick = submit, enabled = password.text.isNotEmpty() && !checking) {
                    Text(stringResource(R.string.ui_password_open))
                }
            }
        },
    )
}
