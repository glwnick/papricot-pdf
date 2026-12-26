// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.min

/**
 * Small images of whole pages, for the page scroller's preview while the reader drags it (ADR 0014).
 *
 * One page renders at a time. While one renders, only the newest page asked for waits, so a fast drag never queues
 * work for pages already passed, and the engine is at most one page behind the finger. The last few previews are
 * kept, so dragging back shows them at once. Images are made from the engine's pixels on [imageDispatcher].
 *
 * Every function is called on the main thread, and [scope] must run its coroutines there. Compose reads [generation],
 * so a new preview redraws what shows it.
 */
class PagePreviews<I : Any>(
    private val session: DocumentSession,
    private val images: ImageFactory<I>,
    private val scope: CoroutineScope,
    private val imageDispatcher: CoroutineDispatcher,
) {
    /** Changes whenever a preview arrives or a page turns out to be damaged. */
    var generation: Int by mutableIntStateOf(0)
        private set

    private val cache = object : LinkedHashMap<PreviewKey, I>(MAX_PREVIEWS, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PreviewKey, I>): Boolean =
            (size > MAX_PREVIEWS).also { if (it) images.free(eldest.value) }
    }
    private val damaged = HashSet<Int>()
    private var waiting: PreviewKey? = null
    private var rendering: Job? = null
    private var closed = false

    /** The preview of [page] fitted into [width] by [height] pixels, if it has been rendered. */
    operator fun get(page: Int, width: Int, height: Int): I? {
        // Read, so that Compose shows the preview once it arrives.
        generation
        return cache[PreviewKey(page, width, height)]
    }

    /** Whether [page] could not be rendered because it is damaged. */
    fun isDamaged(page: Int): Boolean {
        generation
        return page in damaged
    }

    /** Asks for the preview of [page] fitted into [width] by [height] pixels; replaces any earlier request still waiting. */
    fun request(page: Int, width: Int, height: Int) {
        if (closed || width <= 0 || height <= 0) return
        waiting = PreviewKey(page, width, height)
        if (rendering == null) startNext()
    }

    /** Drops the request waiting and stops the render running, so they do not compete with the page the reader chose. */
    fun stop() {
        waiting = null
        rendering?.cancel()
        rendering = null
    }

    /** Gives the memory of every preview back. */
    fun clear() {
        freeAll()
        generation++
    }

    /** The pages moved: what was rendered may be of others by its number now, and what is on its way is given up. */
    fun forgetPages() {
        stop()
        damaged.clear()
        clear()
    }

    /** Stops all work; the session can be closed afterwards. */
    fun close() {
        closed = true
        stop()
        freeAll()
    }

    /** Images are freed as they leave the cache, so one may be drawn when it was just asked for, and never kept (ADR 0020). */
    private fun freeAll() {
        cache.values.forEach(images::free)
        cache.clear()
    }

    private fun startNext() {
        val key = waiting ?: return
        waiting = null
        if (closed || !isWorthRendering(key)) {
            startNext()
            return
        }
        lateinit var job: Job
        // Started lazily, so the job is registered before it can finish.
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                render(key)
            } finally {
                // A render that was stopped no longer owns the slot; the one after it may already have started.
                if (rendering === job) {
                    rendering = null
                    startNext()
                }
            }
        }
        rendering = job
        job.start()
    }

    private fun isWorthRendering(key: PreviewKey): Boolean =
        key !in cache && key.page !in damaged && key.page in 0 until session.pageCount

    private suspend fun render(key: PreviewKey) {
        try {
            val page = PageIndex(key.page)
            val size = session.pageSize(page)
            val zoom = min(min(key.width / size.width, key.height / size.height), RenderRequest.MAX_ZOOM)
            images.createFrom(session.render(RenderRequest.wholePage(page, size, zoom)), imageDispatcher) { image ->
                if (!closed) {
                    cache.put(key, image)?.let(images::free)
                    generation++
                }
                !closed
            }
        } catch (e: CancellationException) {
            throw e
        } catch (expected: DocumentDamagedException) {
            damaged += key.page
            generation++
        } catch (expected: EngineDiedException) {
            // The page renderer reports it; a preview has nothing to add.
        } catch (e: IllegalStateException) {
            // The session was closed under a render that was already on its way; anything else is a bug.
            if (!closed) throw e
        }
    }

    private data class PreviewKey(val page: Int, val width: Int, val height: Int)

    private companion object {
        /** Previews kept: a drag back and forth over a few pages shows them at once, in well under a megabyte each. */
        const val MAX_PREVIEWS = 8
        const val LOAD_FACTOR = 0.75f
    }
}
