// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.first

/** Tells the reader once that [document] was opened again with what they asked for ([Reopening]). */
@Composable
internal fun ReopenedNotice(document: ShownDocument, messages: SnackbarHostState) {
    val news = document.newsUntold ?: return
    val message = news.sizes?.let { (before, after) -> stringResource(news.text, sizeText(before), sizeText(after)) }
        ?: stringResource(news.text)
    LaunchedEffect(document) {
        snapshotFlow { document.renderer.isViewComplete }.first { it }
        messages.showSnackbar(message)
        document.newsUntold = null
    }
}

/**
 * Tells the reader once that the file is damaged and was repaired to open it, so they know why something may be missing:
 * calmly, after the document shows, and gone by itself. It shows every time such a file is opened, but not
 * again when the screen is recreated after it went.
 */
@Composable
internal fun RepairNotice(document: ShownDocument, messages: SnackbarHostState) {
    if (!document.repairUntold) return
    val message = stringResource(R.string.viewer_repaired)
    LaunchedEffect(document) {
        snapshotFlow { document.renderer.isViewComplete }.first { it }
        messages.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Long)
        document.repairUntold = false
    }
}
