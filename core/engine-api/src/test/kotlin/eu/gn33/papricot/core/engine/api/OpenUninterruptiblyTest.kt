// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OpenUninterruptiblyTest {
    private class Handle {
        @Volatile
        var closed = false
    }

    private val close: (Handle) -> Unit = { it.closed = true }

    @Test
    fun returnsWhatWasOpened() = runBlocking {
        val handle = Handle()
        assertThat(openUninterruptibly(Dispatchers.IO, close) { handle }).isSameInstanceAs(handle)
        assertThat(handle.closed).isFalse()
    }

    /**
     * The user opens another file while the first is being opened: the first open is cancelled while its blocking
     * work runs. That work still finishes, and what it opened must be closed, or a file descriptor or a document leaks.
     */
    @Test
    fun anOpenCancelledWhileItRunsClosesWhatItOpened() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val handle = Handle()
        val opening = async(Dispatchers.Default) {
            openUninterruptibly(Dispatchers.IO, close) {
                started.countDown()
                release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                handle
            }
        }
        assertThat(started.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue()
        opening.cancel()
        release.countDown()

        assertThat(runCatching { opening.await() }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        assertThat(handle.closed).isTrue()
    }

    @Test
    fun failuresOfTheOpenReachTheCaller() = runBlocking {
        val failure = runCatching { openUninterruptibly<Handle>(Dispatchers.IO, close) { throw IOException("gone") } }.exceptionOrNull()
        assertThat(failure).isInstanceOf(IOException::class.java)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
    }
}
