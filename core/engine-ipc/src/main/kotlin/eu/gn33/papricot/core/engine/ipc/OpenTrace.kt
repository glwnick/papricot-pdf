// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.Build
import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

/**
 * Names the steps of opening a document in system traces, so benchmarks can measure each one (docs/adr/0010-startup.md).
 * Sections cost nothing when no trace is being recorded; they need Android 10, and are left out on Android 9.
 */
internal object OpenTrace {
    private val cookies = AtomicInteger()

    /** Runs [block] as the trace section [name], which may suspend and change threads. */
    suspend inline fun <T> section(name: String, block: () -> T): T {
        val cookie = begin(name)
        try {
            return block()
        } finally {
            end(name, cookie)
        }
    }

    fun begin(name: String): Int {
        val cookie = cookies.incrementAndGet()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Trace.beginAsyncSection(name, cookie)
        return cookie
    }

    fun end(name: String, cookie: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Trace.endAsyncSection(name, cookie)
    }
}
