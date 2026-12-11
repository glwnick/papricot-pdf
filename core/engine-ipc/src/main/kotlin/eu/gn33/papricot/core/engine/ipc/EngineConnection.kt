// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.os.RemoteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/** One binding of the engine service, from asking for it until the engine process is gone. */
internal class EngineConnection(private val context: Context) : ServiceConnection, IBinder.DeathRecipient {
    private val connected = CompletableDeferred<IEngineService>()

    @Volatile
    private var dead = false

    @Volatile
    private var binder: IBinder? = null

    /**
     * False once the engine is known to be gone. The death notice ([binderDied]) can arrive after a call has already
     * failed because the process died, so the binder is pinged too, which asks the kernel; without it, an open right
     * after a crash went to the dead engine and failed again. [IBinder.isBinderAlive] does not do: it only turns false
     * with the death notice (seen on Android 9, when a document's text stopped the engine and the next open followed).
     * Blocks for one binder round trip, so it is read off the main thread.
     */
    val isAlive: Boolean get() = !dead && binder?.pingBinder() != false

    suspend fun service(): IEngineService = try {
        withTimeout(CONNECT_TIMEOUT) { connected.await() }
    } catch (expected: TimeoutCancellationException) {
        dead = true
        throw EngineUnavailableException("The engine service did not start in time")
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        try {
            binder.linkToDeath(this, 0)
        } catch (expected: RemoteException) {
            died("The engine process died as it connected")
            return
        }
        // After a crash the system may reconnect this connection; we always start a fresh one instead.
        if (connected.complete(IEngineService.Stub.asInterface(binder))) this.binder = binder else dead = true
    }

    override fun onServiceDisconnected(name: ComponentName) {
        dead = true
    }

    override fun onBindingDied(name: ComponentName) {
        died("The engine service went away")
    }

    override fun onNullBinding(name: ComponentName) {
        died("The engine service returned no binder")
    }

    override fun binderDied() {
        dead = true
    }

    /** The engine is gone; whoever still waits for it hears so now, not when the time to connect is over. */
    private fun died(reason: String) {
        dead = true
        connected.completeExceptionally(EngineUnavailableException(reason))
    }

    fun unbind() {
        dead = true
        try {
            context.unbindService(this)
        } catch (expected: IllegalArgumentException) {
            // Already unbound.
        }
    }

    private companion object {
        val CONNECT_TIMEOUT = 10.seconds
    }
}

/** The engine process could not be started, or died before it could be used. */
internal class EngineUnavailableException(message: String) : Exception(message)
