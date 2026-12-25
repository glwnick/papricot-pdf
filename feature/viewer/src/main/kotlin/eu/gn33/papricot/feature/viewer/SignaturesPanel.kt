// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.verdict
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** Test tag of the list of signatures. */
internal const val SIGNATURES_TAG: String = "signatures"

/**
 * Tells the reader once what came of checking [document]'s signatures, with one action into the panel ([onDetails]): after
 * they were checked, and gone by itself; not again when the screen is recreated.
 */
@Composable
internal fun SignatureNotice(document: ShownDocument, messages: SnackbarHostState, onDetails: () -> Unit) {
    if (!document.signaturesUntold) return
    val words = SignatureWords(LocalContext.current)
    val action = stringResource(R.string.viewer_signed_action)
    val currentOnDetails by rememberUpdatedState(onDetails)
    LaunchedEffect(document) {
        val signatures = document.contents.signatures
        val checked = snapshotFlow {
            signatures.checked ?: emptyList<CheckedSignature>().takeIf { signatures.isUnreadable }
        }.filterNotNull().first()
        val result = if (checked.isEmpty()) {
            null
        } else {
            messages.showSnackbar(words.notice(checked.verdict()), action, withDismissAction = true, SnackbarDuration.Long)
        }
        document.signaturesUntold = false
        if (result == SnackbarResult.ActionPerformed) currentOnDetails()
    }
}

/**
 * The signatures of [document] and what came of checking each. Which are open, and the question whether to trust one's
 * certificate, are kept here rather than in the sheet, whose window keeps nothing when the screen turns.
 */
@Composable
internal fun rememberSignaturesPanel(document: ShownDocument): SidePanel {
    val open = rememberSaveable(document) { mutableStateOf<Set<Int>?>(null) }
    val trusting = rememberSaveable(document) { mutableStateOf<Int?>(null) }
    return remember(document, open, trusting) {
        SidePanel(R.string.viewer_signatures) { bottom, _ ->
            SignaturesPanel(document.contents.signatures, document.changes, open, trusting, bottom)
        }
    }
}

/** [opened] holds the places of the signatures shown with their details, [asked] that of the one the reader may trust. */
@Composable
private fun SignaturesPanel(
    signatures: DocumentSignatures,
    changes: DocumentChanges,
    opened: MutableState<Set<Int>?>,
    asked: MutableState<Int?>,
    bottom: Dp,
) {
    val checked = signatures.checked
    var trusting by asked
    if (checked == null) {
        val state = if (signatures.isUnreadable) R.string.viewer_signatures_unreadable else R.string.viewer_signatures_checking
        About(stringResource(state), Modifier.fillMaxSize().semantics { liveRegion = LiveRegionMode.Polite })
        return
    }
    val open = opened.value ?: if (checked.size == 1) setOf(0) else emptySet()
    LazyColumn(Modifier.fillMaxSize().testTag(SIGNATURES_TAG), contentPadding = PaddingValues(bottom = bottom + 16.dp)) {
        if (changes.hasUnsavedChanges) item(key = "unsaved") { About(stringResource(R.string.viewer_signatures_unsaved)) }
        itemsIndexed(checked, key = { index, _ -> index }) { index, signature ->
            Column {
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val isOpen = index in open
                SignatureRow(signature, isOpen) { opened.value = if (isOpen) open - index else open + index }
                if (isOpen) SignatureDetails(signature, onTrust = { trusting = index })
            }
        }
        limits()
    }
    trusting?.let { checked.getOrNull(it)?.signer }?.let { certificate ->
        TrustDialog(
            certificate,
            onTrust = {
                trusting = null
                signatures.trust(certificate)
            },
            onDismiss = { trusting = null },
        )
    }
    if (signatures.isTrustLost) TrustLost(signatures::forgetTrustLost)
}

/** What no signature here was checked for. */
private fun LazyListScope.limits() {
    item(key = "limits") {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            About(stringResource(R.string.viewer_signatures_limits), Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun About(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
