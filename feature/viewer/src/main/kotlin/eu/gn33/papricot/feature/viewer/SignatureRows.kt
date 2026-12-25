// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.signing.CertificateTrust
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.SignatureIntegrity
import eu.gn33.papricot.core.signing.SignatureVerdict
import eu.gn33.papricot.core.signing.verdict
import eu.gn33.papricot.core.ui.BitmapIcon
import eu.gn33.papricot.core.ui.PlainButton
import java.security.cert.X509Certificate
import eu.gn33.papricot.core.ui.R as UiR

/** Who signed and what came of it, which a tap opens the details of. */
@Composable
internal fun SignatureRow(signature: CheckedSignature, isOpen: Boolean, onClick: () -> Unit) {
    val words = SignatureWords(LocalContext.current)
    val state = stringResource(if (isOpen) R.string.viewer_signature_open else R.string.viewer_signature_closed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = state }
            .heightIn(min = ROW_HEIGHT)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BitmapIcon(signature.verdict.icon, contentDescription = null, Modifier.padding(end = 16.dp), tint = signature.verdict.tint())
        Column(Modifier.weight(1f)) {
            Text(
                words.signer(signature),
                style = givenText(),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                words.verdict(signature),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BitmapIcon(
            if (isOpen) R.drawable.ic_section_open_24 else R.drawable.ic_section_closed_24,
            contentDescription = null,
            Modifier.padding(start = 16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun SignatureDetails(signature: CheckedSignature, onTrust: (X509Certificate) -> Unit) {
    val words = SignatureWords(LocalContext.current)
    Column(Modifier.padding(bottom = 8.dp)) {
        SelectionContainer {
            Column {
                for (fact in words.facts(signature)) Fact(fact)
                signature.signer?.let { certificate ->
                    Text(
                        stringResource(R.string.viewer_certificate),
                        Modifier.padding(start = DETAILS_INDENT, end = 24.dp, top = 16.dp, bottom = 4.dp),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    for (fact in words.certificate(certificate)) Fact(fact)
                }
            }
        }
        val signer = signature.signer
        val canTrust = signature.integrity == SignatureIntegrity.Intact && signature.trust == CertificateTrust.Unknown
        if (signer != null && canTrust) {
            PlainButton(onClick = { onTrust(signer) }, modifier = Modifier.padding(start = DETAILS_INDENT - BUTTON_PADDING, end = 24.dp)) {
                Text(stringResource(R.string.viewer_certificate_trust))
            }
        }
    }
}

/** Read as one: the label, then what there is to say. */
@Composable
private fun Fact(fact: SignatureFact) {
    Column(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(start = DETAILS_INDENT, end = 24.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Text(stringResource(fact.label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            fact.value,
            style = if (fact.isGiven) givenText() else MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Text the document gives keeps its direction, but starts where the panel's text does. */
@Composable
private fun givenText() = MaterialTheme.typography.bodyLarge.copy(
    textDirection = TextDirection.Content,
    textAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left,
)

private val SignatureVerdict.icon: Int
    get() = when (this) {
        SignatureVerdict.Valid -> UiR.drawable.ic_check_circle_24
        SignatureVerdict.NotTrusted, SignatureVerdict.NotChecked -> UiR.drawable.ic_help_24
        SignatureVerdict.ChangedLater -> UiR.drawable.ic_warning_24
        SignatureVerdict.Invalid -> UiR.drawable.ic_error_24
    }

@Composable
private fun SignatureVerdict.tint(): Color = when (this) {
    SignatureVerdict.Valid -> MaterialTheme.colorScheme.primary
    SignatureVerdict.NotTrusted, SignatureVerdict.NotChecked -> MaterialTheme.colorScheme.onSurfaceVariant
    SignatureVerdict.ChangedLater, SignatureVerdict.Invalid -> MaterialTheme.colorScheme.error
}

private val ROW_HEIGHT = 72.dp

/** Where the text of a row starts, after its icon. */
private val DETAILS_INDENT = 64.dp

/** Inside a text button, at its sides, so its words start where the lines above do. */
private val BUTTON_PADDING = 12.dp
