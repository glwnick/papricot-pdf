// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What the reader is told once of [document]: what came of checking its signatures, and that it was only lent. */
@Composable
internal fun DocumentNotices(
    document: ShownDocument,
    messages: SnackbarHostState,
    busy: () -> Boolean,
    saveCopy: () -> Unit,
    showSignatures: () -> Unit,
) {
    ReopenedNotice(document, messages)
    SignatureNotice(document, messages, showSignatures)
    LentNotice(document, messages, busy, saveCopy)
}

/**
 * Tells the reader once that another app only lent the file, so it may not open again from the recent documents, and
 * offers to [saveCopy], which will (docs/adr/0063-lent-documents.md): after what there is to say about the document itself,
 * and gone by itself, once a copy is saved, or as the screen gets [busy]. Not again when the screen is recreated.
 */
@Composable
private fun LentNotice(document: ShownDocument, messages: SnackbarHostState, busy: () -> Boolean, saveCopy: () -> Unit) {
    if (!document.lentUntold) return
    val message = stringResource(R.string.viewer_lent)
    val action = stringResource(R.string.viewer_lent_action)
    val currentSaveCopy by rememberUpdatedState(saveCopy)
    LaunchedEffect(document) {
        snapshotFlow { !document.repairUntold && !document.signaturesUntold && !document.formUntold }.first { it }
        val result = messages.showUnlessBusy(message, action, busy)
        document.lentUntold = false
        if (result == SnackbarResult.ActionPerformed) currentSaveCopy()
    }
}

/**
 * Shows [message] with an [action], if there is one, and a close button, unless the screen is [busy]; it goes as the screen
 * gets busy. Returns what the reader did, or null if it was not shown.
 */
internal suspend fun SnackbarHostState.showUnlessBusy(message: String, action: String?, busy: () -> Boolean): SnackbarResult? {
    if (busy()) return null
    return coroutineScope {
        val busied = launch {
            snapshotFlow { busy() }.first { it }
            currentSnackbarData?.dismiss()
        }
        showSnackbar(message, action, withDismissAction = true, SnackbarDuration.Long).also { busied.cancel() }
    }
}
