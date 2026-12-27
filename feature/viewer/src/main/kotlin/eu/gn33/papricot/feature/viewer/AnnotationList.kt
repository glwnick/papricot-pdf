// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.feature.viewer.canvas.NoteThreads
import eu.gn33.papricot.feature.viewer.canvas.PageMark
import eu.gn33.papricot.feature.viewer.canvas.PageMarks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.TreeMap

/**
 * What a row of the annotation list shows of annotation [id] on [page] (docs/adr/0045-annotation-list.md): its kind,
 * color and the [fill] of a shape or text box (`0xRRGGBB`, null for none), author, text, where it is, and for a note
 * how many [replies] it has and its [state].
 */
@Immutable
internal data class ListedAnnotation(
    val page: Int,
    val id: AnnotationId,
    val kind: AnnotationKind,
    val color: Int?,
    val fill: Int? = null,
    val author: String,
    val text: String,
    val bounds: Rect,
    val replies: Int = 0,
    val state: NoteState? = null,
) {
    /** Unique in the list. */
    val key: String get() = "$page:${id.value}"
}

/** The rows of a page's annotations. */
internal object AnnotationRows {
    /** More of an annotation's text than its row shows, at most. */
    private const val MAX_TEXT = 500

    /**
     * The rows of [page]'s [annotations]: one for each but the replies and statuses of a thread, which its first
     * annotation's row counts, from the top of the page down and then from the left.
     */
    fun of(page: Int, annotations: List<Annotation>): List<ListedAnnotation> {
        val byId = annotations.associateBy { it.id }
        val threads = NoteThreads.of(page, annotations).associateBy { it.id }
        val answers = annotations.filter { it.isAnswer && NoteThreads.rootOf(it, byId)?.let(byId::containsKey) == true }
        val replies = answers.filter { it.content.state == null }.groupingBy { NoteThreads.rootOf(it, byId) }.eachCount()
        val answerIds = answers.mapTo(HashSet()) { it.id }
        return annotations
            // Text added to the page is no annotation to the reader.
            .filter { it.id !in answerIds && it.content.kind != AnnotationKind.PageText }
            .map { annotation ->
                val content = annotation.content
                ListedAnnotation(
                    page = page,
                    id = annotation.id,
                    kind = content.kind,
                    color = content.color,
                    fill = content.interiorColor,
                    author = content.author.trim(),
                    text = content.text.trim().take(MAX_TEXT),
                    bounds = content.bounds,
                    replies = threads[annotation.id]?.replies?.size ?: replies[annotation.id] ?: 0,
                    state = threads[annotation.id]?.state?.takeIf { it != NoteState.None },
                )
            }
            .sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
    }

    private val Annotation.isAnswer: Boolean get() = content.kind == AnnotationKind.Text && content.inReplyTo != null
}

/** Which rows the list shows: of one [kind] and one [author] ("" for none), or all where null. */
@Immutable
internal data class AnnotationFilter(val kind: AnnotationKind? = null, val author: String? = null) {
    fun shows(row: ListedAnnotation): Boolean = (kind == null || row.kind == kind) && (author == null || row.author == author)
}

/**
 * The annotations of [session]'s document as a list (docs/adr/0045-annotation-list.md), read page by page while it is
 * [open], from the reader's page to the end and then from the start, each page once [untilIdle] says the pages on screen
 * are drawn, and read again where [versions] says
 * a page changed since. Used on the main thread, with [scope] running its coroutines there; kept with the document, so the
 * list and its filter outlive the screen. With [only], it has the annotations of that kind alone. [onEngineDied] runs if the
 * engine does not survive the reading.
 */
@Stable
internal class DocumentAnnotationList(
    private val session: DocumentSession,
    private val scope: CoroutineScope,
    private val untilIdle: suspend () -> Unit,
    private val versions: PageVersions,
    private val only: AnnotationKind? = null,
    private val onEngineDied: () -> Unit,
) {
    /** [TooMany]: it stopped at [MAX_ROWS] rows, as nobody goes through more. */
    enum class Progress { Reading, Done, TooMany }

    var progress: Progress by mutableStateOf(Progress.Reading)
        private set

    /** Every row read so far, in the list's order. */
    var rows: List<ListedAnnotation> by mutableStateOf(emptyList())
        private set

    var filter: AnnotationFilter by mutableStateOf(AnnotationFilter())

    /** The annotation the reader went to from the list, marked on its page for a moment; null for none. */
    var marked: ListedAnnotation? by mutableStateOf(null)
        private set

    /** The mark on the annotation gone to, as the current search match is marked. */
    val marks: PageMarks = PageMarks { page ->
        marked?.takeIf { it.page == page }?.let { listOf(PageMark(listOf(quadOf(it.bounds)), isCurrent = true)) }.orEmpty()
    }

    private val byPage = TreeMap<Int, List<ListedAnnotation>>()
    private val readAt = HashMap<Int, Int>()
    private var job: Job? = null
    private var marking: Job? = null

    /** Reads what is not read yet, or changed since, from [page] on, until [close]. */
    fun open(page: Int = 0) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                // Each change of the document reads the pages it changed, from the reader's page again.
                snapshotFlow { versions.latest }.collectLatest { readOutdated(page) }
            } catch (e: CancellationException) {
                throw e
            } catch (expected: EngineDiedException) {
                onEngineDied()
            } catch (expected: IllegalStateException) {
                // Closed meanwhile: there is nothing left to read.
            }
        }
    }

    /** The pages moved: what was read of them is of others by now, and is read again. */
    fun forgetPages() {
        byPage.clear()
        readAt.clear()
        rows = emptyList()
        marked = null
        progress = Progress.Reading
    }

    /** Stops reading; what was read stays, and [open] goes on from there. */
    fun close() {
        job?.cancel()
        job = null
    }

    /** Marks [row] on its page for a moment. */
    fun mark(row: ListedAnnotation) {
        marked = row
        marking?.cancel()
        marking = scope.launch {
            delay(MARK_MS)
            marked = null
        }
    }

    private suspend fun readOutdated(from: Int) {
        val count = session.pageCount
        val start = from.coerceIn(0, maxOf(0, count - 1))
        for (page in (start until count).asSequence() + (0 until start)) {
            val version = versions.of(page)
            if (readAt[page] == version) continue
            if (rows.size >= MAX_ROWS && page !in byPage) {
                progress = Progress.TooMany
                return
            }
            untilIdle()
            val read = AnnotationRows.of(page, annotationsOn(page)).filter { only == null || it.kind == only }
            // Changed or moved while it was read: it is read again with the rest.
            if (versions.of(page) != version) return
            readAt[page] = version
            val before = byPage[page]
            if (read.isEmpty()) byPage.remove(page) else byPage[page] = read
            if (read != before.orEmpty()) rows = byPage.values.flatten().take(MAX_ROWS)
        }
        progress = Progress.Done
    }

    private suspend fun annotationsOn(page: Int): List<Annotation> = try {
        session.annotations(PageIndex(page))
    } catch (expected: DocumentDamagedException) {
        emptyList()
    }

    companion object {
        /** The most rows the list has. */
        const val MAX_ROWS: Int = 10_000

        /** How long an annotation gone to stays marked. */
        const val MARK_MS: Long = 3_000L

        private fun quadOf(bounds: Rect) = Quad(
            Point(bounds.left, bounds.top),
            Point(bounds.right, bounds.top),
            Point(bounds.left, bounds.bottom),
            Point(bounds.right, bounds.bottom),
        )
    }
}
