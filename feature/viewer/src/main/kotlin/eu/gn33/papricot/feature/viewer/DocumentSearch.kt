// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.feature.viewer.SearchResults.Progress
import eu.gn33.papricot.feature.viewer.canvas.PagePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/** A match, the one with [index] on its [page]. */
internal data class FoundHit(val page: Int, val index: Int, val hit: SearchHit) {
    /** In the order of the document. */
    val key: Long get() = (page.toLong() shl Int.SIZE_BITS) or index.toLong()
}

/** What a search for [query] has found so far, in the order of the document, and the match the reader is at. */
@Stable
internal class SearchResults(val query: SearchQuery, private val from: PagePoint) {
    /** [TooMany]: it stopped early, as nobody goes through that many. */
    enum class Progress { Searching, Done, TooMany }

    /** Pages are searched from the reader's to the end, and then those before it, so each list only grows at its end. */
    private val before = mutableStateListOf<FoundHit>()
    private val after = mutableStateListOf<FoundHit>()
    private val byPage = mutableStateMapOf<Int, List<FoundHit>>()

    var progress: Progress by mutableStateOf(Progress.Searching)
        private set

    /** The first match from where the reader was, until they go on to another; null before there is one. */
    var current: FoundHit? by mutableStateOf(null)
        private set

    val count: Int get() = before.size + after.size

    /** Which one of all matches [current] is, from 0; null while there may be more before it. */
    val currentIndex: Int?
        get() = current?.takeIf { progress != Progress.Searching || it.page < from.page || from.page == 0 }?.let(::indexOf)

    val next: FoundHit? get() = neighbor(1)
    val previous: FoundHit? get() = neighbor(-1)

    /** Where [current] is among what was found so far. */
    fun rowOfCurrent(): Int = current?.let(::indexOf) ?: 0

    operator fun get(index: Int): FoundHit = if (index < before.size) before[index] else after[index - before.size]

    fun on(page: Int): List<FoundHit> = byPage[page].orEmpty()

    fun goTo(hit: FoundHit) {
        current = hit
    }

    /** Takes the matches of the next [page]; whether the first one from where the reader was is among them. */
    fun add(page: Int, hits: List<SearchHit>): Boolean {
        if (hits.isEmpty()) return false
        val found = hits.mapIndexed { index, hit -> FoundHit(page, index, hit) }
        byPage[page] = found
        (if (page < from.page) before else after) += found
        if (current != null) return false
        current = if (page == from.page) found.firstOrNull { it.hit.bounds.bottom > from.y } else found.first()
        return current != null
    }

    /** There is nothing more to find; whether the first match turns out to be above where the reader was on their page. */
    fun finish(progress: Progress): Boolean {
        this.progress = progress
        if (current != null) return false
        current = after.firstOrNull()
        return current != null
    }

    private fun indexOf(hit: FoundHit): Int =
        if (hit.page < from.page) before.binarySearchBy(hit.key) { it.key } else before.size + after.binarySearchBy(hit.key) { it.key }

    /** The match [step] after [current], around the ends of the document; null where one between them may not be found yet. */
    private fun neighbor(step: Int): FoundHit? {
        val index = indexOf(current ?: return null)
        val target = index + step
        val isSearching = progress == Progress.Searching
        // From the last one before the reader's page to the first one after it, or back.
        val crossesStart = max(index, target) == before.size
        // From the last one of all to the first, which is known once there is one before the reader's page.
        val startsOver = target == count && before.isEmpty()
        return if (isSearching && (crossesStart || startsOver)) null else get(target.mod(count))
    }
}

/** The match to bring into view; [isFirst] if the search found it, and not the reader chose it. */
internal data class MatchToShow(val found: FoundHit, val isFirst: Boolean)

/** While the reader is still [at] that place, a changed search starts [from] this one. */
internal data class SearchStart(val from: PagePoint, val at: PagePoint) {
    /** Whether [place] is the one the reader was at, less than a line away: it changes a little with the size of the screen. */
    fun isStill(place: PagePoint): Boolean = place.page == at.page && abs(place.y - at.y) < LINE

    private companion object {
        /** In points. */
        const val LINE = 12f
    }
}

/**
 * Searches [session]'s document (ADR 0022), page by page from where the reader is, so the first matches are there at once
 * and the engine does other work in between; before each page, [untilIdle] returns once the pages on screen are drawn.
 * Used on the main thread, with [scope] running its coroutines there. It is kept with the document, so a search goes on when
 * the device is turned. [onEngineDied] runs if the engine does not survive it.
 */
@Stable
internal class DocumentSearch(
    private val session: DocumentSession,
    private val scope: CoroutineScope,
    private val untilIdle: suspend () -> Unit,
    private val onEngineDied: () -> Unit,
) {
    /** Of the latest query that had time to find something; null without one. */
    var results: SearchResults? by mutableStateOf(null)
        private set

    /** Whoever brings it into view sets it to null. */
    var toShow: MatchToShow? by mutableStateOf(null)

    /** The first match, while the reader has not seen it, as they had moved on before it was found. */
    var unseen: FoundHit? by mutableStateOf(null)

    /** Null if the reader did not search, or has finished. */
    var start: SearchStart? = null

    private var query: SearchQuery? = null
    private var job: Job? = null

    /**
     * Looks for [query] [from] a place on, instead of what it looked for before; for nothing if it is null. The reader is
     * [at] another place if the last search took them there.
     */
    fun search(query: SearchQuery?, from: PagePoint, at: PagePoint = from) {
        if (query == this.query) return
        val isTyped = query?.text != this.query?.text
        job?.cancel()
        toShow = null
        unseen = null
        this.query = query
        if (query == null) {
            results = null
            return
        }
        start = SearchStart(from, at)
        job = scope.launch {
            // More letters are likely on their way.
            if (isTyped) delay(TYPING_MS)
            search(SearchResults(query, from), from.page)
        }
    }

    /**
     * The pages moved, and what was found on them is elsewhere: looks for the same again, from the match the reader is at,
     * and leaves the document where it is.
     */
    fun pagesMoved(pages: MovedPages) {
        val query = query ?: return
        val from = results?.current?.let { PagePoint(it.page, it.hit.bounds.top) } ?: start?.from ?: PagePoint(0, 0f)
        start = start?.let { SearchStart(it.from.following(pages), it.at.following(pages)) }
        job?.cancel()
        toShow = null
        unseen = null
        results = null
        val again = from.following(pages)
        job = scope.launch { search(SearchResults(query, again), again.page, show = false) }
    }

    /** The match to go to from the current one, or the current one itself if the reader has not seen it. */
    fun step(forward: Boolean): FoundHit? = unseen ?: results?.run { if (forward) next else previous }

    fun goTo(hit: FoundHit?) {
        results?.goTo(hit ?: return) ?: return
        unseen = null
        toShow = MatchToShow(hit, isFirst = false)
    }

    /** Ends the search and forgets what it found. */
    fun stop() {
        search(null, PagePoint(0, 0f))
        start = null
    }

    private suspend fun search(found: SearchResults, start: Int, show: Boolean = true) {
        try {
            coroutineScope {
                // What the last query found stays until there is something to see instead.
                val showEmpty = launch {
                    delay(PROGRESS_MS)
                    results = found
                }
                val pages = (start until session.pageCount).asSequence() + (0 until start)
                for (page in pages) {
                    val foundFirst = found.add(page, hitsOn(page, found.query).take(MAX_HITS - found.count))
                    if (found.count > 0) results = found
                    if (foundFirst && show) showFirst(found)
                    if (found.count >= MAX_HITS) break
                }
                showEmpty.cancel()
                val foundFirst = found.finish(if (found.count >= MAX_HITS) Progress.TooMany else Progress.Done)
                results = found
                if (foundFirst && show) showFirst(found)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (expected: EngineDiedException) {
            onEngineDied()
        } catch (expected: IllegalStateException) {
            // Closed meanwhile: there is nothing left to search.
            results = null
        }
    }

    private fun showFirst(found: SearchResults) {
        toShow = found.current?.let { MatchToShow(it, isFirst = true) }
    }

    private suspend fun hitsOn(page: Int, query: SearchQuery): List<SearchHit> {
        untilIdle()
        return try {
            session.search(PageIndex(page), query)
        } catch (expected: DocumentDamagedException) {
            emptyList()
        }
    }

    private fun PagePoint.following(pages: MovedPages): PagePoint {
        val now = pages.of(page) ?: return PagePoint(pages.nearest(page), 0f)
        return copy(page = now)
    }

    companion object {
        /** How long after a letter the search starts. */
        const val TYPING_MS = 150L

        /** Progress shows only after this long (docs/design.md section 6). */
        const val PROGRESS_MS = 400L

        /** Not more than the engine finds on a page, so a count that looks exact is. */
        const val MAX_HITS = SearchHit.MAX_ON_PAGE
    }
}
