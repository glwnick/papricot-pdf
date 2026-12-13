// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.model.Rect

/**
 * Rendered page images, at most [budgetBytes] of them unless the view itself needs more (ADR 0009).
 * Evicts the least recently used images first; [trim] never evicts the images it is told to keep.
 * Every image that leaves the cache goes to [onDropped], once, which frees its memory there and then (ADR 0020); so an
 * image may be drawn when it was just asked for, and never kept. Not thread-safe: used on the main thread only.
 *
 * An image whose part of the page changed ([markStale], ADR 0035) stays and is drawn until a new one replaces it, so an
 * edit never leaves a hole; it is no longer [isFresh].
 */
class PageImageCache<I : Any>(val budgetBytes: Long, private val onDropped: (I) -> Unit = {}) {
    init {
        require(budgetBytes > 0) { "Budget must be positive: $budgetBytes" }
    }

    var bytes: Long = 0
        private set

    /** [region] is where on its page, in pixels at its key's zoom, the image is; null for an image of the whole page. */
    private class Entry<I>(val image: I, val bytes: Long, val region: PixelRegion?) {
        var stale = false
    }

    // Access order, so iteration starts at the least recently used image.
    private val entries = LinkedHashMap<PageImageKey, Entry<I>>(INITIAL_CAPACITY, LOAD_FACTOR, true)
    private val byPage = HashMap<Int, MutableSet<PageImageKey>>()

    val size: Int get() = entries.size

    /** The image for [key], counting as a use. */
    operator fun get(key: PageImageKey): I? = entries[key]?.image

    /** Whether [key] is cached, without counting as a use. */
    operator fun contains(key: PageImageKey): Boolean = entries.containsKey(key)

    /** Cached keys of [page], in no particular order. */
    fun keysOf(page: Int): Set<PageImageKey> = byPage[page].orEmpty()

    /** Whether [key] is cached and shows its part of the page as it is now. */
    fun isFresh(key: PageImageKey): Boolean = entries[key]?.stale == false

    /** Caches [image] for [key], which shows [region] of its page; null for the whole page. */
    fun put(key: PageImageKey, image: I, bytes: Long, region: PixelRegion? = null) {
        require(bytes > 0) { "An image takes memory: $bytes" }
        remove(key)
        entries[key] = Entry(image, bytes, region)
        byPage.getOrPut(key.page, ::HashSet) += key
        this.bytes += bytes
    }

    /**
     * Marks the images of [page] that show any of [area] (in page coordinates) as stale, without counting as a use, and
     * returns their keys. An image is touched by an area that comes within a pixel of it, as drawing smooths edges.
     */
    fun markStale(page: Int, area: Rect): Set<PageImageKey> = keysOf(page).filterTo(HashSet()) { key ->
        val entry = entries.getValue(key)
        val region = entry.region
        val margin = 1f / key.zoom
        val touched = region == null || (
            area.left - margin < (region.left + region.width) / key.zoom && area.right + margin > region.left / key.zoom &&
                area.top - margin < (region.top + region.height) / key.zoom && area.bottom + margin > region.top / key.zoom
            )
        if (touched) entry.stale = true
        touched
    }

    /** Evicts least recently used images other than [keep] until the cache fits [budgetBytes], or nothing else is left. */
    fun trim(keep: Set<PageImageKey>) {
        if (bytes <= budgetBytes) return
        val iterator = entries.entries.iterator()
        while (bytes > budgetBytes && iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (key in keep) continue
            iterator.remove()
            forget(key, entry)
        }
    }

    /** Evicts every image except [keep], for example when the app goes to the background. */
    fun retainOnly(keep: Set<PageImageKey>) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (key in keep) continue
            iterator.remove()
            forget(key, entry)
        }
    }

    fun clear() = retainOnly(emptySet())

    private fun remove(key: PageImageKey) {
        entries.remove(key)?.let { forget(key, it) }
    }

    private fun forget(key: PageImageKey, entry: Entry<I>) {
        bytes -= entry.bytes
        byPage[key.page]?.let { keys ->
            keys -= key
            if (keys.isEmpty()) byPage -= key.page
        }
        onDropped(entry.image)
    }

    private companion object {
        const val INITIAL_CAPACITY = 64
        const val LOAD_FACTOR = 0.75f
    }
}
