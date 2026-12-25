// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.signing.CertificateOwner
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.screenMargin

/** Making a certificate for the user themself (docs/adr/0060-certificates.md); [onMade] runs once it is saved. */
@Composable
fun NewCertificateRoute(viewModel: CertificatesViewModel, onBack: () -> Unit, onMade: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    CertificatesEvents(viewModel, snackbars, onMade)
    NewCertificateScreen(state.busy, viewModel::make, onBack, modifier, snackbars)
}

@Composable
internal fun NewCertificateScreen(
    busy: Boolean,
    onMake: (CertificateOwner) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState = remember { SnackbarHostState() },
) {
    val name = rememberTextFieldState()
    val email = rememberTextFieldState()
    val organization = rememberTextFieldState()
    val make = {
        if (name.text.isNotBlank() && !busy) {
            onMake(CertificateOwner(name.text.toString(), email.text.toString(), organization.text.toString()))
        }
    }
    ListScreen(
        stringResource(R.string.sign_certificate_new_title),
        onBack,
        modifier,
        snackbars,
        actions = {
            PlainButton(
                onClick = make,
                enabled = name.text.isNotBlank() && !busy
            ) { Text(stringResource(R.string.sign_certificate_new_make)) }
        },
    ) {
        if (busy) item(key = "busy") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item(key = "form") {
            Column(
                Modifier
                    .widthIn(max = FORM_WIDTH)
                    .padding(horizontal = screenMargin(), vertical = 8.dp)
            ) {
                Text(
                    stringResource(R.string.sign_certificate_new_about),
                    style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OwnerField(name, R.string.sign_certificate_new_name, KeyboardType.Text, ImeAction.Next)
                OwnerField(email, R.string.sign_certificate_new_email, KeyboardType.Email, ImeAction.Next)
                OwnerField(organization, R.string.sign_certificate_new_organization, KeyboardType.Text, ImeAction.Done)
            }
        }
    }
}

@Composable
private fun OwnerField(text: TextFieldState, label: Int, keyboard: KeyboardType, action: ImeAction) {
    LabeledField(text, label, action, Modifier.padding(top = 16.dp), CertificateOwner.MAX_TEXT, keyboard = keyboard)
}

/** A line of text to type, at most [longest] characters, under its [label]. */
@Composable
internal fun LabeledField(
    text: TextFieldState,
    label: Int,
    action: ImeAction,
    modifier: Modifier,
    longest: Int,
    enabled: Boolean = true,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    OutlinedTextField(
        state = text,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        label = { Text(stringResource(label)) },
        inputTransformation = InputTransformation.maxLengthTrim(longest),
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboard,
            capitalization = when {
                keyboard == KeyboardType.Email -> KeyboardCapitalization.None
                else -> KeyboardCapitalization.Words
            },
            imeAction = action,
        ),
    )
}

private val FORM_WIDTH = 480.dp
