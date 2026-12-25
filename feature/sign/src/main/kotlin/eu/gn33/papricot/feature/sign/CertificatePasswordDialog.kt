// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.PrivateKeyboard
import eu.gn33.papricot.core.ui.R as UiR

/** Asks for the password of the certificate's file that was picked. */
@Composable
internal fun CertificatePasswordDialog(question: PasswordQuestion, onAnswer: (CharArray) -> Unit, onDismiss: () -> Unit) {
    // Not saveable: saved state can be written to disk, and passwords must never be. Each question starts empty.
    val password = remember(question.attempt) { TextFieldState() }
    val submit = {
        val text = password.text
        if (text.isNotEmpty() && !question.checking) onAnswer(CharArray(text.length) { text[it] })
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sign_certificate_password_title)) },
        text = {
            Column {
                Text(
                    stringResource(R.string.sign_certificate_password_message),
                    style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                )
                PrivateKeyboard { PasswordField(question, password, submit) }
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss, enabled = !question.checking) { Text(stringResource(UiR.string.ui_cancel)) }
                PlainButton(onClick = submit, enabled = password.text.isNotEmpty() && !question.checking) {
                    Text(stringResource(R.string.sign_certificate_password_import))
                }
            }
        },
    )
}

@Composable
private fun PasswordField(question: PasswordQuestion, password: TextFieldState, onSubmit: () -> Unit) {
    val focus = remember { FocusRequester() }
    var asked by remember(question.attempt) { mutableStateOf(false) }
    val wrong = question.attempt > 0
    OutlinedSecureTextField(
        state = password,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .focusRequester(focus)
            // A focus request made while the dialog composes is lost; once the field is placed, it is not.
            .onPlaced {
                if (!asked) {
                    asked = true
                    focus.requestFocus()
                }
            },
        label = { Text(stringResource(R.string.sign_certificate_password)) },
        // Always a line, so the dialog keeps its height.
        supportingText = { Text(if (wrong) stringResource(R.string.sign_certificate_password_wrong) else "") },
        isError = wrong,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        onKeyboardAction = { onSubmit() },
    )
}
