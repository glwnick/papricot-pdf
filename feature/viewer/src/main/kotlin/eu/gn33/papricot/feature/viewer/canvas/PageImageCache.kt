// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.engine.api.PageChange.Companion.SMOOTHED_EDGE_PIXELS
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.model.Rect
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Rendered page images, at most [budgetBytes] of them unless the view itself needs more (ADR 0009).
 * Evicts the least recently used images first; [trim] never evicts the images it is told to keep.
 * Every image that leaves the cache goes to [onDropped], once, which frees its memory there and then (ADR 0020); so an
 * image may be drawn when it was just asked for, and never kept. Not thread-safe: used on the main thread only.
 *
 * An image whose part of the page changed ([markStale], ADR 0035) stays and is drawn until a new one replaces it, so an
 * edit never leaves a hole; it is no longer [isFresh]. When what changed is a small part of it, only that part is rendered
 * again and drawn over it as a [Patch] (docs/adr/0048-editing-performance.md), which makes it fresh; an image with
 * several patches is rendered whole again once nothing else waits. [nextRender] says which.
 */
class PageImageCache<I : Any>(val budgetBytes: Long, private val onDropped: (I) -> Unit = {}) {
    init {
        require(budgetBytes > 0) { "Budget must be positive: $budgetBytes" }
    }

    var bytes: Long = 0
        private set

    /** A part of an image rendered again, drawn over it: [region] in the image's own pixels, from its top left. */
    class Patch<I>(val image: I, val region: PixelRegion)

    /** [region] is where on its page, in pixels at its key's zoom, the image is; null if not known, which no patch fits. */
    private class Entry<I>(val image: I, val bytes: Long, val region: PixelRegion?) {
        var stale = false

        /** The pixels of the page (at the key's zoom) that changed since the image and its patches were rendered. */
        var changed: PixelBox? = null
        val patches = ArrayList<Patch<I>>(0)
        var patchBytes = 0L
    }

    /** A box of pixels, right and bottom exclusive. */
    private data class PixelBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        fun union(other: PixelBox) =
            PixelBox(minOf(left, other.left), minOf(top, other.top), maxOf(right, other.right), maxOf(bottom, other.bottom))

        fun intersection(region: PixelRegion): PixelBox? {
            val box = PixelBox(maxOf(left, region.left), maxOf(top, region.top), minOf(right, region.right), minOf(bottom, region.bottom))
            return box.takeIf { it.left < it.right && it.top < it.bottom }
        }

        fun toRegion() = PixelRegion(left, top, right - left, bottom - top)
    }

    // Access order, so iteration starts at the least recently used image.
    private val entries = LinkedHashMap<PageImageKey, Entry<I>>(INITIAL_CAPACITY, LOAD_FACTOR, true)
    private val byPage = HashMap<Int, MutableSet<PageImageKey>>()

    val size: Int get() = entries.size

    /** The image for [key], counting as a use. */
    operator fun get(key: PageImageKey): I? = entries[key]?.image

    /** What is drawn over the image for [key], in the order to draw it; empty unless the page changed since it was rendered. */
    fun patchesOf(key: PageImageKey): List<Patch<I>> = entries[key]?.patches.orEmpty()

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
        if (touched) {
            entry.stale = true
            // Rounded out, and wider by the pixels that smoothing an edge reaches.
            val box = PixelBox(
                floor(area.left * key.zoom).toInt() - SMOOTHED_EDGE_PIXELS,
                floor(area.top * key.zoom).toInt() - SMOOTHED_EDGE_PIXELS,
                ceil(area.right * key.zoom).toInt() + SMOOTHED_EDGE_PIXELS,
                ceil(area.bottom * key.zoom).toInt() + SMOOTHED_EDGE_PIXELS,
            )
            entry.changed = entry.changed?.union(box) ?: box
        }
        touched
    }

    /** What to render next for [key]. */
    fun nextRender(key: PageImageKey): NextRender {
        val entry = entries[key] ?: return NextRender.Whole
        if (!entry.stale) return if (entry.patches.size >= PATCHES_TO_REPLACE) NextRender.WholeWhenIdle else NextRender.Nothing
        val region = entry.region
        // A thumbnail is small, and an image mostly changed or with many patches costs little more to render whole.
        if (region == null || key.isThumbnail || entry.patches.size >= MAX_PATCHES) return NextRender.Whole
        val changed = entry.changed?.intersection(region)?.toRegion() ?: return NextRender.Whole
        return if (changed.pixelCount * MAX_PATCH_SHARE <= region.pixelCount) NextRender.Patch(changed) else NextRender.Whole
    }

    /**
     * Draws [image], rendered from [region] of the page (as [nextRender] gave it), over the image of [key], which is fresh
     * again: no edit came since the render began, or it would have been started again. An image no longer cached takes no
     * patch, which goes to [onDropped].
     */
    fun patch(key: PageImageKey, image: I, bytes: Long, region: PixelRegion) {
        require(bytes > 0) { "An image takes memory: $bytes" }
        val entry = entries[key]
        val origin = entry?.region
        if (entry == null || origin == null) {
            onDropped(image)
            return
        }
        entry.patches += Patch(image, PixelRegion(region.left - origin.left, region.top - origin.top, region.width, region.height))
        entry.patchBytes += bytes
        this.bytes += bytes
        entry.stale = false
        entry.changed = null
    }

    /**
     * Each image goes with its page to where [placeOf] says that is now; those of pages it gives no place are evicted. The
     * order they were used in stays.
     */
    fun movePages(placeOf: (page: Int) -> Int?) {
        val before = entries.entries.map { it.key to it.value }
        entries.clear()
        byPage.clear()
        // Those of pages that are gone first, as others take their numbers.
        val (staying, gone) = before.partition { (key, _) -> placeOf(key.page) != null }
        for ((key, entry) in gone) forget(key, entry)
        for ((key, entry) in staying) {
            val moved = key.copy(page = checkNotNull(placeOf(key.page)))
            entries[moved] = entry
            byPage.getOrPut(moved.page, ::HashSet) += moved
        }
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

    private fun remove(key: PageImageKey) {
        entries.remove(key)?.let { forget(key, it) }
    }

    private fun forget(key: PageImageKey, entry: Entry<I>) {
        bytes -= entry.bytes + entry.patchBytes
        byPage[key.page]?.let { keys ->
            keys -= key
            if (keys.isEmpty()) byPage -= key.page
        }
        onDropped(entry.image)
        entry.patches.forEach { onDropped(it.image) }
    }

    private companion object {
        const val INITIAL_CAPACITY = 64
        const val LOAD_FACTOR = 0.75f

        /** Patches after which an image is rendered whole again while nothing else waits. */
        const val PATCHES_TO_REPLACE = 4

        /** Patches an image takes at most, when edits come without a pause, which bounds what drawing it costs. */
        const val MAX_PATCHES = 32

        /** A change larger than one part in this many of an image renders it whole, which costs little more. */
        const val MAX_PATCH_SHARE = 2
    }
}

/** What to render for an image: [PageImageCache.nextRender]. */
sealed interface NextRender {
    /** It shows its part of the page as it is now. */
    data object Nothing : NextRender

    /** It is missing, or changed in a way best rendered whole. */
    data object Whole : NextRender

    /** It is right, with several patches that a whole new image would replace while nothing else waits. */
    data object WholeWhenIdle : NextRender

    /** Only [region] of the page (in pixels at the key's zoom) changed, to be drawn over it as a patch. */
    data class Patch(val region: PixelRegion) : NextRender
}

/** Evicts every image. */
internal fun PageImageCache<*>.clear() = retainOnly(emptySet())
