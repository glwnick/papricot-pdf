// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.feature.viewer.canvas.PagePoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One entry of a table of contents: [depth] 0 is the top level, [parent] the entry it is below (-1 at the top level), and
 * [end] the index after the last entry below it.
 */
internal data class OutlineEntry(
    val index: Int,
    val title: String,
    val target: LinkTarget?,
    val depth: Int,
    val parent: Int,
    val end: Int,
) {
    val hasChildren: Boolean get() = end > index + 1
}

/** A document's table of contents, each entry before the ones below it (ADR 0021). Plain Kotlin, tested on the JVM. */
internal class Outline private constructor(val entries: List<OutlineEntry>) {
    /** Whether any entry has others below it, so the list needs room to open and close them. */
    val isNested: Boolean = entries.any { it.depth > 0 }

    /** The entries that lead to a page, in the order of their places in the document. */
    private val byPlace: List<OutlineEntry> = entries.filter { it.target is LinkTarget.Page }.sortedWith(compareBy(PLACES) { it.place })

    /** The entries to show when those in [open] show what is below them. */
    fun shown(open: Set<Int>): List<OutlineEntry> = buildList {
        var index = 0
        while (index < entries.size) {
            val entry = entries[index]
            add(entry)
            index = if (entry.index in open) index + 1 else entry.end
        }
    }

    /**
     * The section [place] is in: the last one that starts at or before it, or the one [chosen] (its index) where that
     * starts right there, as sections without a place on their page all do. Null before the first one.
     */
    fun sectionAt(place: PagePoint, chosen: Int? = null): OutlineEntry? {
        chosen?.let(entries::getOrNull)?.takeIf { it.target is LinkTarget.Page && it.place == place }?.let { return it }
        val after = byPlace.binarySearch { if (PLACES.compare(it.place, place) <= 0) -1 else 1 }
        return byPlace.getOrNull(-after - 2)
    }

    /** The entries [entry] is below, from the closest one up. */
    fun above(entry: OutlineEntry): Sequence<OutlineEntry> = generateSequence(
        entries.getOrNull(entry.parent)
    ) { entries.getOrNull(it.parent) }

    /**
     * What is open at first: as many levels as still make a short list, so a small table of contents shows whole and a
     * large one its chapters; a single entry at the top, such as the title of the book, is always open.
     */
    fun openAtFirst(): Set<Int> {
        var open = emptySet<Int>()
        var depth = 0
        while (true) {
            val level = entries.filter { it.depth == depth && it.hasChildren }
            val shown = entries.count { it.depth <= depth + 1 }
            val isTitle = depth == 0 && entries.count { it.depth == 0 } == 1
            if (level.isEmpty() || shown > SHORT_LIST && !isTitle) return open
            open = open + level.map { it.index }
            depth++
        }
    }

    companion object {
        /** As many rows as a tall screen shows. */
        private const val SHORT_LIST = 20

        private val PLACES = compareBy<PagePoint>({ it.page }, { it.y })

        private val OutlineEntry.place: PagePoint
            get() = (target as LinkTarget.Page).let { PagePoint(it.page.value, it.point?.y ?: 0f) }

        fun of(items: List<OutlineItem>): Outline {
            val entries = mutableListOf<OutlineEntry>()
            fun add(items: List<OutlineItem>, depth: Int, parent: Int) {
                for (item in items) {
                    val index = entries.size
                    val entry = OutlineEntry(index, titleOf(item.title), item.target, depth, parent, end = index + 1)
                    entries += entry
                    add(item.children, depth + 1, index)
                    entries[index] = entry.copy(end = entries.size)
                }
            }
            add(items, depth = 0, parent = -1)
            return Outline(entries)
        }

        /** Files break lines in titles where their pages did, and some have control characters in them. */
        private fun titleOf(title: String): String = title.replace(BLANKS, " ").trim()

        private val BLANKS = Regex("[\\s\\p{Cntrl}\\p{Z}]+")
    }
}

/** What the table of contents panel shows. */
internal sealed interface OutlineState {
    data object Reading : OutlineState

    data object Unreadable : OutlineState

    data class Read(val outline: Outline) : OutlineState
}

/**
 * The table of contents of [session]'s document, read when it is first opened, so opening a document never waits for it.
 * Used on the main thread. [onEngineDied] runs if the engine does not survive it.
 */
@Stable
internal class DocumentOutline(
    private val session: DocumentSession,
    private val dispatcher: CoroutineDispatcher,
    /** How many times edits, undos and redos changed the outline: what is read is read again after a change. */
    val version: () -> Int,
    private val onEngineDied: () -> Unit,
) {
    /** Null until it is first read. */
    var state: OutlineState? by mutableStateOf(null)
        private set

    /** The entries the reader left open; null before they first saw it. Kept for as long as the document is open. */
    var open: Set<Int>? = null

    /** The entry the reader last went to, by its index. */
    var chosen: Int? by mutableStateOf(null)

    private val reading = Mutex()

    /** The [version] the outline was read at. */
    private var readAt = 0

    /**
     * Reads it, unless that is done since the outline last changed; what could not be read is tried again. What was read
     * before a change stays shown while it is read again. The engine does nothing else with the document meanwhile, so
     * this ends when the caller is cancelled, as nobody waits for it any longer.
     */
    suspend fun read() = reading.withLock {
        val at = version()
        if (state is OutlineState.Read && readAt == at) return@withLock
        val before = state
        if (before !is OutlineState.Read) state = OutlineState.Reading
        state = try {
            OutlineState.Read(withContext(dispatcher) { Outline.of(session.outline()) }).also { readAt = at }
        } catch (e: CancellationException) {
            state = before.takeIf { it is OutlineState.Read }
            throw e
        } catch (expected: DocumentDamagedException) {
            OutlineState.Unreadable
        } catch (expected: EngineDiedException) {
            onEngineDied()
            OutlineState.Unreadable
        } catch (expected: IllegalStateException) {
            // Closed meanwhile.
            OutlineState.Unreadable
        }
    }
}
