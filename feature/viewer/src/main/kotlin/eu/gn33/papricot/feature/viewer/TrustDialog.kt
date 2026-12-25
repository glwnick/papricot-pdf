// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import java.security.cert.X509Certificate
import eu.gn33.papricot.core.ui.R as UiR

/** Asks before trusting [certificate], with what to compare it by, as only its owner can tell that it is theirs. */
@Composable
internal fun TrustDialog(certificate: X509Certificate, onTrust: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_certificate_trust_title)) },
        text = {
            Text(
                stringResource(R.string.viewer_certificate_trust_message, SignatureWords.fingerprint(certificate)),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
            )
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(UiR.string.ui_cancel)) }
                PlainButton(onClick = onTrust) { Text(stringResource(R.string.viewer_certificate_trust_confirm)) }
            }
        },
    )
}

@Composable
internal fun TrustLost(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(R.string.viewer_certificate_trust_lost)) },
        confirmButton = { PlainButton(onClick = onDismiss) { Text(stringResource(UiR.string.ui_ok)) } },
    )
}
