// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * What [read] finds on pages, read when first needed and kept for the last [capacity] pages, so asking again is answered at
 * once.
 * Used on the main thread, where [scope] must run its coroutines.
 *
 * The engine cannot be interrupted while it reads a page's text, so reading runs in [scope]: a caller that gives up goes on at
 * once, and the next one finds the reading under way, or its result.
 */
internal class RecentPages<T : Any>(
    private val scope: CoroutineScope,
    private val capacity: Int = MAX_PAGES,
    private val read: suspend (PageIndex) -> T,
) {
    private val pages = object : LinkedHashMap<Int, Deferred<T?>>(capacity, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Deferred<T?>>): Boolean = size > capacity
    }

    /** Null where the page cannot be read: damaged, the engine gone (the renderer reports it), or closed meanwhile. */
    suspend fun of(page: Int): T? {
        val reading = pages.getOrPut(page) { scope.async { readOrNull(page) } }
        // What could not be read is tried again the next time.
        return reading.await() ?: null.also { pages.remove(page, reading) }
    }

    private suspend fun readOrNull(page: Int): T? = try {
        read(PageIndex(page))
    } catch (expected: DocumentDamagedException) {
        null
    } catch (expected: EngineDiedException) {
        null
    } catch (expected: IllegalStateException) {
        null
    }

    private companion object {
        const val MAX_PAGES = 8
        const val LOAD_FACTOR = 0.75f
    }
}
