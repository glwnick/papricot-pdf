// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

/** The text of a page, to select; null if it cannot be read. */
fun interface PageTextSource {
    suspend fun textOf(page: Int): PageText?
}

/** Text of [session]'s pages, put in order on [dispatcher]. */
internal class SessionTexts(session: DocumentSession, scope: CoroutineScope, dispatcher: CoroutineDispatcher) : PageTextSource {
    private val pages = RecentPages(scope) { page -> withContext(dispatcher) { PageText(session.textLayout(page)) } }

    override suspend fun textOf(page: Int): PageText? = pages.of(page)
}

/** A place between the characters of a page's text. */
data class TextPlace(val page: Int, val offset: Int) : Comparable<TextPlace> {
    override fun compareTo(other: TextPlace): Int = compareValuesBy(this, other, TextPlace::page, TextPlace::offset)
}

/** The text between two places, which may be on different pages. */
data class SelectedText(val start: TextPlace, val end: TextPlace) {
    init {
        require(start < end) { "Nothing between $start and $end" }
    }

    val pages: IntRange get() = start.page..end.page

    /** The offsets on [page], whose text is [length] long. */
    fun on(page: Int, length: Int): IntRange {
        val from = if (page == start.page) start.offset else 0
        val until = if (page == end.page) end.offset else length
        return if (page in pages) from.coerceAtMost(length) until until.coerceAtMost(length) else IntRange.EMPTY
    }

    /** From the start of this or of [other], whichever is first, to the last end. */
    operator fun plus(other: SelectedText): SelectedText = SelectedText(minOf(start, other.start), maxOf(end, other.end))

    companion object {
        /** Null if there is nothing between the places, which can be in either order. */
        fun between(one: TextPlace, other: TextPlace): SelectedText? =
            if (one == other) null else SelectedText(minOf(one, other), maxOf(one, other))

        /** The whole text, without knowing how long it is. */
        fun all(pageCount: Int): SelectedText = SelectedText(TextPlace(0, 0), TextPlace(pageCount - 1, Int.MAX_VALUE))
    }
}

/** Which end of the selection a handle is at. */
enum class SelectionEnd { Start, End }

/**
 * The selected text of a document (ADR 0023). Only the pages on screen need their text for it ([show]), so selecting a whole
 * document costs no more than selecting a word.
 */
@Stable
class TextSelection internal constructor(internal val source: PageTextSource, selected: SelectedText? = null) {
    var selected: SelectedText? by mutableStateOf(selected)
        private set

    /** Whether the reader is changing the selection with a finger. */
    var isDragging: Boolean by mutableStateOf(false)
        internal set

    /** The handle the reader holds, if it is one. */
    var heldEnd: SelectionEnd? by mutableStateOf(null)
        internal set

    private val texts = mutableStateMapOf<Int, PageText>()

    /** The end that keys move. */
    private var keyEnd = SelectionEnd.End

    /** Found once for each change, not for each move of the document. */
    private val areas = mutableMapOf<Int, State<List<Quad>>>()

    fun select(text: SelectedText?) {
        if (text?.start != selected?.start) keyEnd = SelectionEnd.End
        selected = text
        if (text == null) texts.clear()
    }

    /** Reads what it takes to show the selection on [pages], the ones on screen. */
    suspend fun show(pages: List<Int>) {
        texts.keys.retainAll(pages.toSet())
        areas.keys.retainAll(pages.toSet())
        val selected = selected ?: return
        for (page in pages) if (page in selected.pages && page !in texts) textOf(page)
    }

    private suspend fun textOf(page: Int): PageText? = texts[page] ?: source.textOf(page)?.also { texts[page] = it }

    /** The word within [reach] points of [point] on [page]; null if there is none. */
    suspend fun wordAt(page: Int, point: Point, reach: Float): SelectedText? =
        source.textOf(page)?.let { text -> text.wordAt(point, reach)?.let { selectedText(page, it) } }

    /** The place in the text that [point] means, which is on [page] or beside it. */
    suspend fun placeAt(page: Int, point: Point): TextPlace = TextPlace(page, textOf(page)?.offsetAt(point) ?: 0)

    private fun selectedText(page: Int, offsets: IntRange) = SelectedText(TextPlace(page, offsets.first), TextPlace(page, offsets.last + 1))

    /**
     * Moves the end of the selection that keys move by a [step], [forward] or back, as Shift with an arrow key does in text,
     * over the pages of a document of [pageCount]; the other end stays where it is. The end the keys move is the last, until
     * it goes past the other. Returns the page the moved end is on and its edge there, to keep in view; null if nothing moved.
     */
    suspend fun moveEnd(step: TextStep, forward: Boolean, pageCount: Int): Pair<Int, TextEdge>? {
        val selected = selected ?: return null
        val (moving, anchor) = if (keyEnd == SelectionEnd.End) selected.end to selected.start else selected.start to selected.end
        // A selection is never empty: one step more goes past the other end.
        val place = stepFrom(moving, step, forward, pageCount)?.let { if (it == anchor) stepFrom(it, step, forward, pageCount) else it }
            ?: return null
        select(SelectedText.between(anchor, place))
        keyEnd = if (place < anchor) SelectionEnd.Start else SelectionEnd.End
        return textOf(place.page)?.edgeAt(place.offset, isEnd = keyEnd == SelectionEnd.End)?.let { place.page to it }
    }

    /** A [step] from [place], on to the next or last page with text when it reaches the end of its own. */
    private suspend fun stepFrom(place: TextPlace, step: TextStep, forward: Boolean, pageCount: Int): TextPlace? {
        val text = source.textOf(place.page) ?: return null
        text.step(place.offset.coerceAtMost(text.text.length), step, forward)?.let { return TextPlace(place.page, it) }
        // A line step goes to the first line of the next page (or the last of the one before), not on from it.
        val pages = if (forward) place.page + 1 until pageCount else place.page - 1 downTo 0
        for (page in pages.take(MAX_EMPTY_PAGES)) {
            val other = source.textOf(page) ?: continue
            val entered = when (step) {
                TextStep.Line -> other.lineEntry(forward, from = text, place.offset)
                else -> other.step(if (forward) 0 else other.text.length, step, forward)
            }
            entered?.let { return TextPlace(page, it) }
        }
        return null
    }

    /** The areas of the selection on [page], as far as its text is read. */
    fun areasOn(page: Int): List<Quad> = areas.getOrPut(page) { derivedStateOf { findAreas(page) } }.value

    private fun findAreas(page: Int): List<Quad> {
        val text = texts[page] ?: return emptyList()
        val offsets = selected?.on(page, text.text.length) ?: return emptyList()
        return if (offsets.isEmpty()) emptyList() else text.areas(offsets.first, offsets.last + 1)
    }

    /** The edge of the selected text at its [end], and its page; null if that page is not on screen. */
    fun edge(end: SelectionEnd): Pair<Int, TextEdge>? {
        val selected = selected ?: return null
        val place = if (end == SelectionEnd.Start) selected.start else selected.end
        return texts[place.page]?.edgeAt(place.offset, isEnd = end == SelectionEnd.End)?.let { place.page to it }
    }

    companion object {
        /** Pages without text that keys move the selection over, at most, before it stays where it is. */
        private const val MAX_EMPTY_PAGES = 20

        /** A selection beyond the last of [pageCount] pages is gone: it is from before the file was replaced by a shorter one. */
        internal fun saver(source: PageTextSource, pageCount: Int): Saver<TextSelection, List<Int>> = Saver(
            save = { selection -> selection.selected?.run { listOf(start.page, start.offset, end.page, end.offset) }.orEmpty() },
            restore = { saved ->
                val places = saved.chunked(2) { (page, offset) -> TextPlace(page, offset) }
                val selected = if (places.isEmpty()) null else SelectedText(places.first(), places.last())
                TextSelection(source, selected?.takeIf { it.end.page < pageCount })
            },
        )
    }
}
