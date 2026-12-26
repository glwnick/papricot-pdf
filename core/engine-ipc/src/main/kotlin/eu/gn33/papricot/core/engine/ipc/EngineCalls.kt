// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.util.Log
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs what the app asks of the engine on the binder thread it came on. Binder carries only a few exception types, so
 * argument and state errors are thrown as they are and every other failure becomes an error code: a bug in the engine never
 * crashes it with an exception binder cannot carry.
 */
internal class EngineCalls {
    /** Calls the app may cancel, by request id. */
    private val cancellable = ConcurrentHashMap<Long, Deferred<Unit>>()

    /** Runs [block] and returns an EngineProtocol error code. */
    fun run(block: suspend CoroutineScope.() -> Unit): Int = try {
        runBlocking(block = block)
        EngineProtocol.OK
    } catch (expected: CancellationException) {
        EngineProtocol.ERROR_CANCELLED
    } catch (e: IllegalArgumentException) {
        throw e
    } catch (e: IllegalStateException) {
        throw e
    } catch (e: SignerRefusedException) {
        throw e
    } catch (expected: DocumentDamagedException) {
        EngineProtocol.ERROR_DAMAGED
    } catch (expected: IOException) {
        EngineProtocol.ERROR_NOT_WRITTEN
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.w(TAG, "Unexpected engine failure", e)
        EngineProtocol.ERROR_INTERNAL
    }

    /** Runs [block] so that cancel([requestId]) aborts it. */
    fun run(requestId: Long, block: suspend () -> Unit): Int = run {
        val work = async { block() }
        cancellable[requestId] = work
        try {
            work.await()
        } finally {
            cancellable.remove(requestId)
        }
    }

    fun cancel(requestId: Long) {
        cancellable[requestId]?.cancel()
    }

    private companion object {
        const val TAG = "PapricotEngine"
    }
}
