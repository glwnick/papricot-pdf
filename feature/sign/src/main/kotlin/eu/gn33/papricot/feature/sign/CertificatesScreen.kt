// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.res.Resources
import android.net.Uri
import android.security.KeyChain
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.signing.SavedCertificate
import eu.gn33.papricot.core.ui.IconButtonWithTooltip
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import java.security.cert.X509Certificate
import java.time.Instant
import eu.gn33.papricot.core.ui.R as UiR

/** The certificates documents are signed with (docs/adr/0060-certificates.md): seeing them and adding more. */
@Composable
fun CertificatesRoute(
    viewModel: CertificatesViewModel,
    onBack: () -> Unit,
    onOpen: (id: String) -> Unit,
    onMake: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    LifecycleStartEffect(viewModel) {
        viewModel.load()
        onStopOrDispose { }
    }
    CertificatesEvents(viewModel, snackbars)
    val actions = CertificatesActions(
        open = { onOpen(it.id) },
        import = rememberFilePicker(snackbars, viewModel::import),
        fromAndroid = rememberAndroidChooser(viewModel),
        make = onMake,
        trust = rememberFilePicker(snackbars, viewModel::trust),
        distrust = { viewModel.distrust(it) },
    )
    CertificatesScreen(state, actions, onBack, modifier, snackbars)
    state.password?.let { CertificatePasswordDialog(it, viewModel::answer, viewModel::dismissPassword) }
}

/** What the user can do on the certificates screen. */
internal class CertificatesActions(
    val open: (SavedCertificate) -> Unit = {},
    val import: () -> Unit = {},
    val fromAndroid: () -> Unit = {},
    val make: () -> Unit = {},
    val trust: () -> Unit = {},
    val distrust: (X509Certificate) -> Unit = {},
)

/**
 * Says what [viewModel] has to say on a certificates screen; [onMade] runs once a certificate was made, which leaves the screen:
 * what is said after that is left for the next one to say.
 */
@Composable
internal fun CertificatesEvents(viewModel: CertificatesViewModel, snackbars: SnackbarHostState, onMade: (() -> Unit)? = null) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(viewModel) {
        viewModel.events.takeWhile { event ->
            snackbars.currentSnackbarData?.dismiss()
            when (event) {
                CertificatesEvent.Made -> onMade?.invoke()
                is CertificatesEvent.Say -> scope.launch { snackbars.showSnackbar(resources.getString(event.message)) }
                is CertificatesEvent.Removed -> scope.launch {
                    val isUndone = snackbars.undoes(resources, R.string.sign_certificate_removed)
                    if (isUndone) viewModel.putBack(event.certificate)
                }
                is CertificatesEvent.Distrusted -> scope.launch {
                    val isUndone = snackbars.undoes(resources, R.string.sign_trusted_removed)
                    if (isUndone) viewModel.distrust(event.certificate, again = true)
                }
            }
            onMade == null || event != CertificatesEvent.Made
        }.collect()
    }
}

/** Says [message], and whether the user took back what it says. */
private suspend fun SnackbarHostState.undoes(resources: Resources, message: Int): Boolean {
    val undo = resources.getString(UiR.string.ui_undo)
    return showSnackbar(resources.getString(message), undo, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed
}

/** Opens the system's file picker for a certificate's file, which providers give many types, so every file is offered. */
@Composable
private fun rememberFilePicker(snackbars: SnackbarHostState, onPick: (ContentResolver, Uri) -> Unit): () -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPick(context.contentResolver, uri)
    }
    return {
        try {
            pick.launch(arrayOf("*/*"))
        } catch (expected: ActivityNotFoundException) {
            val _ = scope.launch { snackbars.showSnackbar(resources.getString(UiR.string.ui_no_picker)) }
        }
    }
}

/** Opens Android's own list of certificates, where the user chooses one this app may sign with. */
@Composable
private fun rememberAndroidChooser(viewModel: CertificatesViewModel): () -> Unit {
    val activity: Activity? = LocalActivity.current
    return {
        activity?.let { shown ->
            KeyChain.choosePrivateKeyAlias(
                shown,
                // Android answers on a thread of its own.
                { name -> shown.runOnUiThread { viewModel.addFromAndroid(name) } },
                arrayOf("RSA", "EC"),
                null,
                null,
                -1,
                null,
            )
        }
    }
}

@Composable
internal fun CertificatesScreen(
    state: CertificatesUiState,
    actions: CertificatesActions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState = remember { SnackbarHostState() },
    now: Instant = remember { Instant.now() },
) {
    ListScreen(stringResource(R.string.sign_certificates_title), onBack, modifier, snackbars) {
        val certificates = state.certificates ?: return@ListScreen
        if (state.busy) item(key = "busy") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item(key = "about") {
            Text(
                stringResource(R.string.sign_certificates_about),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
            )
        }
        if (certificates.isNotEmpty()) {
            sectionHeading(R.string.sign_certificates_yours)
            items(certificates, key = { it.id }) { certificate ->
                LinkRow(certificateTitle(certificate), certificateSummary(certificate, now), { actions.open(certificate) })
            }
        }
        adding(actions, enabled = !state.busy)
        trusted(state.trusted, actions, now, enabled = !state.busy)
    }
}

/** Whose signatures the user trusts besides those Android does. */
private fun LazyListScope.trusted(certificates: List<X509Certificate>, actions: CertificatesActions, now: Instant, enabled: Boolean) {
    sectionHeading(R.string.sign_trusted)
    items(certificates, key = { "trusted-" + it.serialNumber + it.issuerX500Principal.name + it.hashCode() }) { certificate ->
        val name = certificateTitle(certificate)
        val label = stringResource(R.string.sign_trusted_remove, name)
        Row(Modifier.fillMaxWidth().padding(start = screenMargin(), end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}.padding(vertical = 12.dp)) {
                Text(name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    certificateSummary(certificate, now),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButtonWithTooltip(UiR.drawable.ic_delete_24, label) { actions.distrust(certificate) }
        }
    }
    item(key = "trust") {
        LinkRow(
            stringResource(R.string.sign_trusted_add),
            stringResource(R.string.sign_trusted_add_summary),
            { if (enabled) actions.trust() },
        )
    }
}

private fun LazyListScope.adding(actions: CertificatesActions, enabled: Boolean) {
    fun whenFree(action: () -> Unit): () -> Unit = { if (enabled) action() }
    sectionHeading(R.string.sign_certificates_add)
    item(key = "import") {
        LinkRow(
            stringResource(R.string.sign_certificate_import),
            stringResource(R.string.sign_certificate_import_summary),
            whenFree(actions.import)
        )
    }
    item(key = "android") {
        LinkRow(
            stringResource(R.string.sign_certificate_android),
            stringResource(R.string.sign_certificate_android_summary),
            whenFree(actions.fromAndroid)
        )
    }
    item(key = "make") {
        LinkRow(
            stringResource(R.string.sign_certificate_make),
            stringResource(R.string.sign_certificate_make_summary),
            whenFree(actions.make)
        )
    }
}
