// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Runs [open], blocking work that cannot be interrupted and opens something (a file, a document), in [context], and
 * hands the result to the caller. If the caller is cancelled meanwhile, [open] still finishes, [close] releases what it
 * opened, and the cancellation is thrown; nothing opened is ever lost.
 *
 * `withContext(context + NonCancellable)` alone is not enough: returning to a cancelled caller throws the cancellation
 * and drops the result, so a check after it never sees what was opened.
 */
suspend fun <T> openUninterruptibly(context: CoroutineContext, close: (T) -> Unit, open: () -> T): T {
    val opened = OpenedValue<T>()
    try {
        val result = withContext(context + NonCancellable) { open().also(opened::set) }
        currentCoroutineContext().ensureActive()
        return result
    } catch (e: CancellationException) {
        opened.ifSet(close)
        throw e
    }
}

/** The value [openUninterruptibly] opened, if any; written on the worker, read by the caller after it resumes. */
private class OpenedValue<T> {
    @Volatile
    private var isSet = false

    @Volatile
    private var value: T? = null

    fun set(opened: T) {
        value = opened
        isSet = true
    }

    @Suppress("UNCHECKED_CAST") // Set only through set(), with a T.
    fun ifSet(block: (T) -> Unit) {
        if (isSet) block(value as T)
    }
}
