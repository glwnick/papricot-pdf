// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.signing.CertificateSource
import eu.gn33.papricot.core.signing.SavedCertificate
import eu.gn33.papricot.core.signing.isSelfSigned
import eu.gn33.papricot.core.signing.issuerName
import eu.gn33.papricot.core.signing.subjectName
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import eu.gn33.papricot.core.ui.R as UiR

/** What the certificate [id] says, and deleting it, after which [onBack] runs. */
@Composable
fun CertificateRoute(viewModel: CertificatesViewModel, id: String, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val certificates = state.certificates
    val certificate = certificates?.firstOrNull { it.id == id }
    LaunchedEffect(certificates == null) { if (certificates == null) viewModel.load() }
    // Its last look stays while the screen goes away, as it is no longer in the list then.
    val shown = remember(id) { mutableStateOf(certificate) }
    if (certificate != null) shown.value = certificate
    val gone = certificates != null && certificate == null
    LaunchedEffect(gone) { if (gone) onBack() }
    shown.value?.let { CertificateScreen(it, onDelete = { viewModel.delete(it) }, onBack = onBack, modifier = modifier) }
}

@Composable
internal fun CertificateScreen(certificate: SavedCertificate, onDelete: () -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    val fromAndroid = certificate.source == CertificateSource.Android
    ListScreen(stringResource(R.string.sign_certificate_title), onBack, modifier, remember { SnackbarHostState() }) {
        details(certificate)
        item(key = "delete") {
            LinkRow(
                stringResource(if (fromAndroid) R.string.sign_certificate_remove else R.string.sign_certificate_delete),
                if (fromAndroid) stringResource(R.string.sign_certificate_remove_summary) else null,
                // One of Android's own can be put back; a key deleted here cannot.
                { if (fromAndroid) onDelete() else deleting = true },
                Modifier.padding(top = 16.dp),
            )
        }
    }
    if (deleting) {
        DeleteCertificateDialog(
            certificate,
            onDelete = {
                deleting = false
                onDelete()
            },
            onDismiss = { deleting = false },
        )
    }
}

private fun LazyListScope.details(certificate: SavedCertificate) {
    val own = certificate.certificate
    sectionHeading(R.string.sign_certificate_owner)
    val subject = own.subjectName
    detail(R.string.sign_certificate_name, subject.name)
    detail(R.string.sign_certificate_organization, subject.organization)
    detail(R.string.sign_certificate_email, subject.email)
    sectionHeading(R.string.sign_certificate_issuer)
    if (own.isSelfSigned) {
        item(key = "self") { Detail(null, stringResource(R.string.sign_certificate_self_about)) }
    } else {
        val issuer = own.issuerName
        detail(R.string.sign_certificate_name, issuer.name)
        detail(R.string.sign_certificate_organization, issuer.organization)
    }
    sectionHeading(R.string.sign_certificate_validity)
    item(key = "from") { Detail(stringResource(R.string.sign_certificate_valid_from), shownDate(own.notBefore)) }
    item(key = "until") { Detail(stringResource(R.string.sign_certificate_valid_until), shownDate(own.notAfter)) }
    sectionHeading(R.string.sign_certificate_technical)
    item(key = "key") { Detail(stringResource(R.string.sign_certificate_key), keyText(own)) }
    item(key = "place") {
        val place = if (certificate.source == CertificateSource.Android) {
            R.string.sign_certificate_place_android
        } else {
            R.string.sign_certificate_place_app
        }
        Detail(stringResource(R.string.sign_certificate_place), stringResource(place))
    }
    detail(R.string.sign_certificate_serial, hex(own.serialNumber.toByteArray()))
    detail(R.string.sign_certificate_fingerprint, hex(MessageDigest.getInstance("SHA-256").digest(own.encoded)))
}

/** The part [label] of the section before; nothing if the certificate says nothing of it. */
private fun LazyListScope.detail(label: Int, value: String) {
    if (value.isNotEmpty()) item { Detail(stringResource(label), value) }
}

@Composable
private fun Detail(label: String?, value: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = screenMargin(), vertical = 8.dp),
    ) {
        if (label != null) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SelectionContainer { Text(value, style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph)) }
    }
}

@Composable
private fun keyText(certificate: X509Certificate): String = when (val key = certificate.publicKey) {
    is RSAPublicKey -> stringResource(R.string.sign_certificate_key_rsa, key.modulus.bitLength())
    is ECPublicKey -> stringResource(R.string.sign_certificate_key_ec, key.params.order.bitLength())
    else -> key.algorithm
}

/** [bytes] as certificate programs write them, in pairs with spaces between, so long ones wrap. */
private fun hex(bytes: ByteArray): String = bytes.joinToString(" ", LEFT_TO_RIGHT, END_OF_DIRECTION) { "%02X".format(it) }

/** Around bytes, which read from left to right in every language, or those without a letter would change places. */
private const val LEFT_TO_RIGHT = "\u2066"
private const val END_OF_DIRECTION = "\u2069"

@Composable
private fun DeleteCertificateDialog(certificate: SavedCertificate, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val made = certificate.source == CertificateSource.Made
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sign_certificate_delete_title)) },
        text = {
            Text(
                stringResource(if (made) R.string.sign_certificate_delete_made else R.string.sign_certificate_delete_imported),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
            )
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(UiR.string.ui_cancel)) }
                PlainButton(onClick = onDelete) { Text(stringResource(R.string.sign_delete)) }
            }
        },
    )
}
