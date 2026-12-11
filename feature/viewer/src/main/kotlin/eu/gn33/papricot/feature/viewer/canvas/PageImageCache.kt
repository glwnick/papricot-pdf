// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

/**
 * Rendered page images, at most [budgetBytes] of them unless the view itself needs more (ADR 0009).
 * Evicts the least recently used images first; [trim] never evicts the images it is told to keep.
 * Every image that leaves the cache goes to [onDropped], once, which frees its memory there and then (ADR 0020); so an
 * image may be drawn when it was just asked for, and never kept. Not thread-safe: used on the main thread only.
 */
class PageImageCache<I : Any>(val budgetBytes: Long, private val onDropped: (I) -> Unit = {}) {
    init {
        require(budgetBytes > 0) { "Budget must be positive: $budgetBytes" }
    }

    var bytes: Long = 0
        private set

    private class Entry<I>(val image: I, val bytes: Long)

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

    fun put(key: PageImageKey, image: I, bytes: Long) {
        require(bytes > 0) { "An image takes memory: $bytes" }
        remove(key)
        entries[key] = Entry(image, bytes)
        byPage.getOrPut(key.page, ::HashSet) += key
        this.bytes += bytes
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
