// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select

/**
 * Tells the reader [message] in [messages], with Undo, for the last change made to [file]; the message goes once another
 * change is made. If the reader chooses Undo, the change is taken back while it is still the last one, also when another
 * was on its way then ([ShownFile.undoIfLast]). Returns whether it was taken back; throws as [ShownFile.undoIfLast] does.
 */
internal suspend fun offerUndo(file: ShownFile, messages: SnackbarHostState, resources: Resources, message: String): Boolean {
    val changes = file.changes
    val after = changes.steps
    val chosen = coroutineScope {
        messages.currentSnackbarData?.dismiss()
        val undone = async {
            messages.showSnackbar(
                message,
                actionLabel = resources.getString(R.string.viewer_undo),
                // Time to read it and decide; Android keeps one with an action longer still while TalkBack is on.
                duration = SnackbarDuration.Long,
            ) == SnackbarResult.ActionPerformed
        }
        val changed = async { snapshotFlow { changes.steps }.first { it != after } }
        val takeBack = select {
            undone.onAwait { it }
            changed.onAwait { false }
        }
        if (!undone.isCompleted) messages.currentSnackbarData?.dismiss()
        changed.cancel()
        takeBack
    }
    return chosen && file.undoIfLast(after)
}
