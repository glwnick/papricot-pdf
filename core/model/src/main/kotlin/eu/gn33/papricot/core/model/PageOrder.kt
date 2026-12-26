// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/**
 * Where the pages of a document went when they were moved, deleted or added (docs/adr/0064-page-changes.md): for each page
 * now, the page it was before, or none for one that is new.
 */
class PageOrder private constructor(private val origins: IntArray, val previousCount: Int) {
    private val places: IntArray by lazy {
        IntArray(previousCount) { NEW }.also { places -> origins.forEachIndexed { now, before -> if (before != NEW) places[before] = now } }
    }

    /** How many pages the document has now. */
    val pageCount: Int get() = origins.size

    /** Whether every page is where it was, and none is new or gone. */
    val isUnchanged: Boolean get() = pageCount == previousCount && origins.indices.all { origins[it] == it }

    /** The page [now] was before; null for a new one. */
    fun originOf(now: PageIndex): PageIndex? = origins[now.value].takeIf { it != NEW }?.let(::PageIndex)

    /** Where the page that was [before] is now; null if it is gone. */
    fun placeOf(before: PageIndex): PageIndex? = places[before.value].takeIf { it != NEW }?.let(::PageIndex)

    /**
     * The page to show in place of the one that was [before]: itself wherever it went, or if it is gone, the one that
     * followed it, or else came before it, that is still there.
     */
    fun nearestTo(before: PageIndex): PageIndex {
        val following = (before.value until previousCount).firstOrNull { places[it] != NEW }
        val nearest = following ?: (before.value downTo 0).firstOrNull { places[it] != NEW }
        return PageIndex(nearest?.let { places[it] } ?: before.value.coerceAtMost(pageCount - 1))
    }

    /** The way back: what undoes this. */
    fun inverse(): PageOrder = PageOrder(places.copyOf(), pageCount)

    /** For each page now, the page it was before, or [NEW]. */
    fun toIntArray(): IntArray = origins.copyOf()

    override fun equals(other: Any?): Boolean =
        other is PageOrder && other.previousCount == previousCount && other.origins.contentEquals(origins)

    override fun hashCode(): Int = 31 * origins.contentHashCode() + previousCount

    override fun toString(): String = "PageOrder(${origins.joinToString()} of $previousCount)"

    companion object {
        /** Stands for a page that was not there before, in [of] and [toIntArray]. */
        const val NEW: Int = -1

        /** Every one of [pageCount] pages where it was. */
        fun unchanged(pageCount: Int): PageOrder = PageOrder(IntArray(pageCount) { it }, pageCount)

        /** The pages now, each as the page it was of [previousCount], or [NEW]; no page is in two places. */
        fun of(origins: IntArray, previousCount: Int): PageOrder {
            require(origins.isNotEmpty() && previousCount > 0) { "A document has at least one page" }
            val seen = BooleanArray(previousCount)
            for (origin in origins) {
                if (origin == NEW) continue
                require(origin in 0 until previousCount && !seen[origin]) { "Page $origin of $previousCount, or named twice" }
                seen[origin] = true
            }
            return PageOrder(origins.copyOf(), previousCount)
        }
    }
}
