// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.SearchExcerpt
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.feature.viewer.canvas.PageText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** What the reader wants marked wherever it is in the document. */
internal sealed interface Wanted {
    data class Words(val query: SearchQuery) : Wanted

    data class Shape(val pattern: RedactionPattern) : Wanted
}

/** Something found on [page], the one at [index] there: its [areas], and the text around it. */
internal class FoundToMark(val page: Int, val index: Int, val areas: List<Quad>, val excerpt: SearchExcerpt) {
    /** Unique among what was found. */
    val key: Long get() = (page.toLong() shl Int.SIZE_BITS) or index.toLong()
}

/**
 * Finds everything to mark for redaction in [session]'s document (docs/adr/0080-redaction.md), page by page, each once
 * [untilIdle] says that the pages on screen are drawn, looking for patterns on [work]. What marks cover already is only
 * counted. All of it is chosen until the reader says otherwise.
 *
 * Used on the main thread, with [scope] running its coroutines there; kept with the document, so it outlives the screen.
 * [onEngineDied] runs if the engine does not survive it.
 */
@Stable
internal class RedactionFinder(
    private val session: DocumentSession,
    private val scope: CoroutineScope,
    private val work: CoroutineDispatcher,
    private val untilIdle: suspend () -> Unit,
    private val onEngineDied: () -> Unit,
) {
    /** [TooMany]: it stopped at [MAX_FOUND], as nobody looks through more. */
    enum class Progress { Idle, Searching, Done, TooMany }

    var progress: Progress by mutableStateOf(Progress.Idle)
        private set

    /** How much of the document was looked through, from 0 to 1. */
    val portion: Float get() = if (session.pageCount == 0) 1f else pagesDone.toFloat() / session.pageCount

    /** What was found, in the order of the document. */
    val found: List<FoundToMark> get() = all

    /** How much more was found that is marked already. */
    var alreadyMarked: Int by mutableIntStateOf(0)
        private set

    /** Pages that could not be read, on which nothing can be found. */
    var unreadable: Int by mutableIntStateOf(0)
        private set

    private var pagesDone by mutableIntStateOf(0)
    private val all = mutableStateListOf<FoundToMark>()
    private val leftOut = mutableStateSetOf<Long>()
    private var wanted: Wanted? = null
    private var job: Job? = null

    /** What the reader leaves chosen. */
    val chosen: List<FoundToMark> get() = all.filter { it.key !in leftOut }

    val chosenCount: Int get() = all.size - leftOut.size

    fun isChosen(one: FoundToMark): Boolean = one.key !in leftOut

    fun choose(one: FoundToMark, isChosen: Boolean) {
        val _ = if (isChosen) leftOut.remove(one.key) else leftOut.add(one.key)
    }

    fun chooseAll(areChosen: Boolean) {
        leftOut.clear()
        if (!areChosen) leftOut += all.map { it.key }
    }

    /** Looks for [wanted] instead of what it looked for before; for nothing if it is null. */
    fun find(wanted: Wanted?) {
        if (wanted == this.wanted) return
        val isTyped = wanted is Wanted.Words && this.wanted is Wanted.Words
        forget()
        this.wanted = wanted ?: return
        progress = Progress.Searching
        job = scope.launch {
            // More letters are likely on their way.
            if (isTyped) delay(DocumentSearch.TYPING_MS)
            search(wanted)
        }
    }

    /** What was found is of the document as it was: it is let go, and looked for again when asked. */
    fun forget() {
        job?.cancel()
        wanted = null
        all.clear()
        leftOut.clear()
        alreadyMarked = 0
        unreadable = 0
        pagesDone = 0
        progress = Progress.Idle
    }

    private suspend fun search(wanted: Wanted) {
        try {
            for (page in 0 until session.pageCount) {
                untilIdle()
                add(page, wanted)
                pagesDone = page + 1
                if (all.size >= MAX_FOUND) {
                    progress = Progress.TooMany
                    return
                }
            }
            progress = Progress.Done
        } catch (e: CancellationException) {
            throw e
        } catch (expected: EngineDiedException) {
            onEngineDied()
        } catch (expected: IllegalStateException) {
            // Closed meanwhile: there is nothing left to search.
        }
    }

    private suspend fun add(page: Int, wanted: Wanted) {
        try {
            val hits = when (wanted) {
                is Wanted.Words -> session.search(PageIndex(page), wanted.query)
                is Wanted.Shape -> hitsOf(page, wanted.pattern)
            }
            if (hits.isEmpty()) return
            val marks = marksOn(page)
            val (covered, open) = hits.partition { hit -> hit.quads.all { it.isUnder(marks) } }
            alreadyMarked += covered.size
            all += open.take(MAX_FOUND - all.size).mapIndexed { index, hit -> FoundToMark(page, index, hit.quads, hit.excerpt) }
        } catch (expected: DocumentDamagedException) {
            unreadable++
        }
    }

    private suspend fun hitsOf(page: Int, pattern: RedactionPattern): List<SearchHit> {
        val layout = session.textLayout(PageIndex(page))
        return withContext(work) {
            val text = PageText(layout)
            val line = text.text.replace('\n', ' ')
            pattern.find(text.text).mapNotNull { place ->
                text.areas(place.first, place.last + 1).ifEmpty { null }?.let { SearchHit(it, excerptOf(line, place)) }
            }
        }
    }

    private suspend fun marksOn(page: Int): List<Rect> = session.annotations(PageIndex(page))
        .filter { it.content.kind == AnnotationKind.Redact }
        .flatMap { mark -> mark.content.quads.map { it.bounds }.ifEmpty { listOf(mark.content.bounds) } }

    companion object {
        /** The most it finds. */
        const val MAX_FOUND: Int = SearchHit.MAX_ON_PAGE
    }
}

/** The words of [line] around [place], cut from it first, as a page may be one line of a million letters. */
private fun excerptOf(line: String, place: IntRange): SearchExcerpt {
    val from = max(0, place.first - SearchExcerpt.CONTEXT)
    val to = min(line.length, place.last + 1 + SearchExcerpt.CONTEXT)
    return SearchExcerpt.of(line.substring(from, to), place.first - from, place.last + 1 - from)
}

/** Whether [marks] cover this area: its ends and its middle, as marks made by others are seldom exactly as high as the text. */
private fun Quad.isUnder(marks: List<Rect>): Boolean {
    val start = middleOf(upperLeft, lowerLeft)
    val end = middleOf(upperRight, lowerRight)
    return listOf(start, middleOf(start, end), end).all { point -> marks.any { it.isNear(point) } }
}

private fun middleOf(one: Point, other: Point) = Point((one.x + other.x) / 2, (one.y + other.y) / 2)

private fun Rect.isNear(point: Point): Boolean =
    point.x in left - REACH..right + REACH && point.y in top - REACH..bottom + REACH

/** How far beside a mark what it covers may end, in points. */
private const val REACH = 1f
