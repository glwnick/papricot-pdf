// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.tracing.Trace
import java.util.concurrent.atomic.AtomicInteger

/**
 * Names steps in system traces, so benchmarks can measure each one: opening a document (docs/adr/0010-startup.md) and
 * going to a page (docs/adr/0014-page-navigation.md). A section may suspend and change threads.
 */
internal interface TraceSections {
    /** Starts the section [name] and returns the cookie that ends it. */
    fun begin(name: String): Int

    fun end(name: String, cookie: Int)

    /** Traces nothing: for JVM tests, where Android's classes are stubs that tracing cannot call. */
    object None : TraceSections {
        override fun begin(name: String): Int = 0

        override fun end(name: String, cookie: Int) = Unit
    }
}

/** Runs [block] as the trace section [name]. */
internal suspend inline fun <T> TraceSections.section(name: String, block: () -> T): T {
    val cookie = begin(name)
    try {
        return block()
    } finally {
        end(name, cookie)
    }
}

/**
 * The app's trace sections, in system traces. They cost nothing when no trace is being recorded. AndroidX tracing
 * writes them on Android 9 too, where the platform has no public call for them.
 * The engine side has its own copy in `:core:engine-ipc`, for Android 10 and later; feature modules do not depend on it.
 */
internal object OpenTrace : TraceSections {
    private val cookies = AtomicInteger()

    override fun begin(name: String): Int {
        val cookie = cookies.incrementAndGet()
        Trace.beginAsyncSection(name, cookie)
        return cookie
    }

    override fun end(name: String, cookie: Int) {
        Trace.endAsyncSection(name, cookie)
    }
}
