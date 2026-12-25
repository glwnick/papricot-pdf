// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.ui.FilledButton
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.SwitchRow
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.Date
import eu.gn33.papricot.core.ui.R as UiR

/** Where the signing screen leads: [back], the certificates, making a handwritten signature, and the document once [done]. */
class SignDocumentNavigation(
    val back: () -> Unit,
    val certificates: () -> Unit,
    val newSignature: () -> Unit,
    /** The signed document is in the file just created, or in the document's own if null. */
    val done: (copy: String?) -> Unit,
)

/**
 * Signing [document] digitally (docs/adr/0061-signing-flow.md): with which certificate, what the signature shows, how that
 * looks, and into a copy or the file itself. The handwritten signatures to choose from are those of [signatures].
 */
@Composable
fun SignDocumentRoute(
    document: DocumentToSign,
    viewModel: SignDocumentViewModel,
    signatures: SignaturesViewModel,
    navigation: SignDocumentNavigation,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LifecycleStartEffect(viewModel, document) {
        viewModel.start(document)
        viewModel.load()
        onStopOrDispose { }
    }
    SignDocumentEvents(document, viewModel, snackbars, navigation.done)
    // What is being signed or written is waited for.
    BackHandler(enabled = state.busy) {}
    SignDocumentScreen(
        document,
        state,
        modifier,
        SignatureTexts(viewModel.reason, viewModel.location),
        SignDocumentActions(
            back = { if (!state.busy) navigation.back() },
            // With none to choose from, the certificates' own screen has the ways to get one.
            certificate = {
                if (state.certificates.isNullOrEmpty()) {
                    navigation.certificates()
                } else {
                    viewModel.open(
                        SigningSheet.Certificate
                    )
                }
            },
            picture = { on -> if (on) viewModel.open(SigningSheet.Picture) else viewModel.show(null) },
            sign = { asCopy -> viewModel.sign(asCopy, resources) },
        ),
        snackbars,
    )
    when (state.sheet) {
        SigningSheet.Certificate -> CertificateSheet(
            state.certificates.orEmpty(),
            state.chosen,
            onChoose = viewModel::choose,
            onManage = {
                viewModel.open(null)
                navigation.certificates()
            },
            onDismiss = { viewModel.open(null) },
        )
        SigningSheet.Picture -> SignatureSheetRoute(
            signatures,
            date = null,
            onChoose = { picture, _ -> viewModel.show(picture) },
            onNew = navigation.newSignature,
            onDismiss = { viewModel.open(null) },
        )
        null -> Unit
    }
}

/** Does what [viewModel] asks for once: a message in [snackbars], the system's picker for the copy, or [onDone]. */
@Composable
private fun SignDocumentEvents(
    document: DocumentToSign,
    viewModel: SignDocumentViewModel,
    snackbars: SnackbarHostState,
    onDone: (String?) -> Unit,
) {
    val resources = LocalResources.current
    val done by rememberUpdatedState(onDone)
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PDF_TYPE)) { viewModel.copyInto(it?.toString()) }
    LaunchedEffect(viewModel, document) {
        viewModel.events.collect { event ->
            snackbars.currentSnackbarData?.dismiss()
            when (event) {
                is SignDocumentEvent.Say -> launch { snackbars.showSnackbar(resources.getString(event.message)) }
                is SignDocumentEvent.Done -> done(event.copy)
                SignDocumentEvent.ChooseCopy -> try {
                    create.launch(resources.getString(R.string.sign_document_copy_name, document.name.withoutPdf()) + PDF_ENDING)
                } catch (expected: ActivityNotFoundException) {
                    viewModel.noPicker(UiR.string.ui_no_picker)
                }
            }
        }
    }
}

private fun String.withoutPdf(): String = if (endsWith(PDF_ENDING, ignoreCase = true)) dropLast(PDF_ENDING.length) else this

/** The texts the user types on the signing screen. */
internal class SignatureTexts(val reason: TextFieldState, val location: TextFieldState)

/** What the user can do on the signing screen. */
internal class SignDocumentActions(
    val back: () -> Unit = {},
    val certificate: () -> Unit = {},
    val picture: (on: Boolean) -> Unit = {},
    val sign: (asCopy: Boolean) -> Unit = {},
)

@Composable
internal fun SignDocumentScreen(
    document: DocumentToSign,
    state: SignDocumentUiState,
    modifier: Modifier = Modifier,
    texts: SignatureTexts = SignatureTexts(rememberTextFieldState(), rememberTextFieldState()),
    actions: SignDocumentActions = SignDocumentActions(),
    snackbars: SnackbarHostState = remember { SnackbarHostState() },
) {
    val now = remember { Date() }
    ListScreen(stringResource(R.string.sign_document_title), actions.back, modifier, snackbars) {
        if (state.certificates == null) return@ListScreen
        if (state.busy) item(key = "busy") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item(key = "preview") {
            val reason = texts.reason.text.trim().toString()
            val location = texts.location.text.trim().toString()
            state.chosen?.let { SignaturePreview(document, SignatureWords(it, reason, location, now), state.picture) }
        }
        sectionHeading(R.string.sign_document_as)
        item(key = "certificate") { CertificateRow(state, now.toInstant(), actions.certificate) }
        sectionHeading(R.string.sign_document_details)
        item(key = "picture") {
            SwitchRow(
                stringResource(R.string.sign_document_picture),
                stringResource(R.string.sign_document_picture_summary),
                state.picture != null,
                { if (!state.busy) actions.picture(it) },
            )
        }
        item(key = "reason") { DetailField(texts.reason, R.string.sign_document_reason, ImeAction.Next, enabled = !state.busy) }
        item(key = "location") { DetailField(texts.location, R.string.sign_document_location, ImeAction.Done, enabled = !state.busy) }
        signing(document, state, now.toInstant(), actions.sign)
    }
}

@Composable
private fun CertificateRow(state: SignDocumentUiState, now: Instant, onClick: () -> Unit) {
    val chosen = state.chosen
    if (chosen == null) {
        LinkRow(
            stringResource(R.string.sign_document_certificate_choose),
            stringResource(R.string.sign_document_certificate_none),
            onClick,
        )
    } else {
        LinkRow(certificateTitle(chosen), certificateSummary(chosen, now), { if (!state.busy) onClick() })
    }
}

@Composable
private fun DetailField(text: TextFieldState, label: Int, action: ImeAction, enabled: Boolean) {
    LabeledField(
        text,
        label,
        action,
        Modifier.padding(start = screenMargin(), end = screenMargin(), top = 8.dp, bottom = 8.dp),
        NewSignature.MAX_TEXT,
        enabled,
    )
}

private fun LazyListScope.signing(document: DocumentToSign, state: SignDocumentUiState, now: Instant, sign: (asCopy: Boolean) -> Unit) {
    if (document.hasUnsavedChanges) {
        item(key = "unsaved") {
            Text(
                stringResource(R.string.sign_document_unsaved),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
            )
        }
    }
    item(key = "sign") {
        val enabled = !state.busy && state.chosen?.isValidAt(now) == true
        FlowRow(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = screenMargin(), vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            if (document.canReplaceFile) {
                PlainButton(onClick = { sign(false) }, enabled = enabled) { Text(stringResource(R.string.sign_document_file)) }
            }
            FilledButton(onClick = { sign(true) }, enabled = enabled) { Text(stringResource(R.string.sign_document_copy)) }
        }
    }
}

private const val PDF_TYPE = "application/pdf"
private const val PDF_ENDING = ".pdf"
