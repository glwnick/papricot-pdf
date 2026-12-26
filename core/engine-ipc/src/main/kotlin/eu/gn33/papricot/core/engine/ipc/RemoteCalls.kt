// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.RemoteException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Makes a blocking binder call on the IO dispatcher. With [onCancel], cancelling the caller asks the engine to abort, then
 * waits for the call to return. Without, cancelling the caller waits for the call all the same: a binder call cannot be
 * interrupted.
 */
internal suspend fun <T> binderCall(onCancel: (() -> Unit)?, block: () -> T): T {
    val result = if (onCancel == null) {
        withContext(Dispatchers.IO) { block() }
    } else {
        coroutineScope {
            val call = async(Dispatchers.IO) { block() }
            try {
                call.await()
            } catch (e: CancellationException) {
                try {
                    onCancel()
                } catch (ignored: RemoteException) {
                    // The engine is gone; nothing to abort.
                }
                throw e
            }
        }
    }
    currentCoroutineContext().ensureActive()
    return result
}
