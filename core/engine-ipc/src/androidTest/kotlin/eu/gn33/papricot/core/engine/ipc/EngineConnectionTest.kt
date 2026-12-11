// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.content.ComponentName
import android.os.Binder
import android.os.DeadObjectException
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test
import org.junit.runner.RunWith

/** The engine process can die at any moment while the app connects to it; whoever waits must hear of it at once. */
@RunWith(AndroidJUnit4::class)
class EngineConnectionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = ComponentName(context, EngineService::class.java)

    @Test
    fun anEngineThatDiesAsItConnectsIsReportedAtOnce() = assertReported { onServiceConnected(name, DeadBinder()) }

    @Test
    fun aBindingThatDiesBeforeItConnectsIsReportedAtOnce() = assertReported { onBindingDied(name) }

    private fun assertReported(happens: EngineConnection.() -> Unit) = runBlocking {
        val connection = EngineConnection(context)
        connection.happens()
        val outcome = withTimeoutOrNull(AT_ONCE_MS) { runCatching { connection.service() } }
        assertWithMessage("reported at once").that(outcome).isNotNull()
        assertWithMessage("what was reported").that(outcome?.exceptionOrNull()).isInstanceOf(EngineUnavailableException::class.java)
        assertWithMessage("alive").that(connection.isAlive).isFalse()
    }

    /** The binder of a process that is gone. */
    private class DeadBinder : Binder() {
        override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) = throw DeadObjectException()
    }

    private companion object {
        const val AT_ONCE_MS = 2_000L
    }
}
