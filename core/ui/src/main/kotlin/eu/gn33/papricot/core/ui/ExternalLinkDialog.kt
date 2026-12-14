// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch

/**
 * Asks before a link to [uri], in a document or in the app, opens in another app, showing the whole address; says so if it
 * is one that does not open ([ExternalAddress]). [onMessage] shows a short message once the dialog is gone.
 *
 * This is the only place that opens an address, and only after "Open" (docs/design.md section 11).
 */
@Composable
fun ExternalLinkDialog(uri: String, onMessage: (String) -> Unit, onClose: () -> Unit) {
    val address = remember(uri) { ExternalAddress.of(uri) }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val noApp = stringResource(R.string.ui_link_no_app)
    val copied = stringResource(R.string.ui_link_copied)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (address.canOpen) R.string.ui_link_title else R.string.ui_link_blocked_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                AddressText(address)
                Text(
                    stringResource(if (address.canOpen) R.string.ui_link_outside else R.string.ui_link_blocked),
                    Modifier.padding(top = 16.dp),
                )
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipData.newPlainText(address.text, address.text).toClipEntry())
                            onClose()
                            // Android 13 and newer say it themselves.
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onMessage(copied)
                        }
                    },
                ) { Text(stringResource(R.string.ui_link_copy)) }
                PlainButton(onClick = onClose) {
                    Text(stringResource(if (address.canOpen) R.string.ui_cancel else R.string.ui_close))
                }
                if (address.canOpen) {
                    PlainButton(
                        onClick = {
                            onClose()
                            if (!context.open(address)) onMessage(noApp)
                        },
                    ) { Text(stringResource(R.string.ui_link_open)) }
                }
            }
        },
    )
}

/** The whole address, with the website's name standing out; always left to right, as addresses are. */
@Composable
private fun AddressText(address: ExternalAddress) {
    val host = address.host
    Text(
        text = buildAnnotatedString {
            append(address.text)
            if (host != null) addStyle(SpanStyle(fontWeight = FontWeight.Bold), host.first, host.last + 1)
        },
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr, lineBreak = LineBreak.Simple),
    )
}

/** Hands [address] to the app that opens such addresses; false if there is none. */
private fun Context.open(address: ExternalAddress): Boolean = try {
    // Browsable: only activities that expect addresses from untrusted places.
    startActivity(
        Intent(Intent.ACTION_VIEW, address.text.toUri())
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
    true
} catch (expected: ActivityNotFoundException) {
    false
} catch (expected: SecurityException) {
    // An app that says it opens them and lets no other start it, or one this profile may not start.
    false
}
