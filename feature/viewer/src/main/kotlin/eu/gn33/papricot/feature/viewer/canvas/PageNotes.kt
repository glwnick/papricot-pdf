// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.feature.viewer.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A note on [page] (docs/adr/0043-notes.md): [note], a text annotation that answers none, the [replies] to it and to them
 * in the order they were written, and the latest [status] set on it, a reply with a review state; null for none.
 */
@Immutable
data class NoteThread(val page: Int, val note: Annotation, val replies: List<Annotation>, val status: Annotation?) {
    val id: AnnotationId get() = note.id

    /** The review state set on the note last, if any. */
    val state: NoteState? get() = status?.content?.state
}

/** The notes among a page's annotations, with their threads. */
internal object NoteThreads {
    /**
     * The notes of [page] among its [annotations], in the order the page has them. A reply belongs to the note it answers,
     * or that the reply it answers belongs to; replies to anything else, or to a reply that is gone, belong to none. Replies
     * are in the order they were written when each says when, else in the page's order, which is the order apps add them.
     */
    fun of(page: Int, annotations: List<Annotation>): List<NoteThread> {
        val byId = annotations.associateBy { it.id }
        val notes = annotations.filter { it.content.kind == AnnotationKind.Text && it.content.inReplyTo == null }
        val answers = annotations
            .filter { it.content.kind == AnnotationKind.Text && it.content.inReplyTo != null }
            .groupBy { rootOf(it, byId) }
        return notes.map { note ->
            val thread = inWrittenOrder(answers[note.id].orEmpty())
            val (statuses, replies) = thread.partition { it.content.state != null }
            NoteThread(page, note, replies, statuses.lastOrNull { it.content.state?.isReview == true })
        }
    }

    /** The annotation [reply] answers in the end: the first up its chain that answers none, or null for a chain that loops. */
    fun rootOf(reply: Annotation, byId: Map<AnnotationId, Annotation>): AnnotationId? {
        val seen = HashSet<AnnotationId>()
        var current = reply
        while (true) {
            val answered = current.content.inReplyTo ?: return current.id
            if (!seen.add(current.id)) return null
            current = byId[answered] ?: return null
        }
    }

    private fun inWrittenOrder(replies: List<Annotation>): List<Annotation> =
        if (replies.all { it.created != null }) replies.sortedBy { it.created } else replies
}

/**
 * The notes on the pages of a document (docs/adr/0043-notes.md), and the annotations they are among, which annotate mode
 * selects and erases (docs/adr/0044-selecting-and-erasing.md): read from the [session] as the pages come on screen and
 * again once the document changed (a new version, given to [load]), shown as they were until then. Only used on the
 * main thread.
 */
@Stable
class DocumentNotes internal constructor(private val read: suspend (page: Int) -> List<Annotation>) {
    internal constructor(session: DocumentSession) : this({ page -> annotationsOf(session, page) })

    /** The notes of each page read, by page. */
    val ofPages: Map<Int, List<NoteThread>> get() = notes

    private val notes = mutableStateMapOf<Int, List<NoteThread>>()
    private val annotations = mutableStateMapOf<Int, List<Annotation>>()

    /** The annotations of [page] as last read, in the page's order; null while the page was not read. */
    fun annotationsOn(page: Int): List<Annotation>? = annotations[page]

    /** The annotations of [page] in the document's [version], read now unless they were already. */
    suspend fun annotationsNow(page: Int, version: Int): List<Annotation> {
        if (readFrom[page] != version) reload(page, version)
        return annotations[page].orEmpty()
    }

    /** The version of the document the notes of each page were read from. */
    private val readFrom = HashMap<Int, Int>()

    /**
     * The thread of note [id] on [page]: as last read while the page was not read, null once it was and has none; [last]
     * is what was shown of it before.
     */
    fun threadOf(page: Int, id: AnnotationId, last: NoteThread?): NoteThread? {
        val threads = notes[page] ?: return last
        return threads.firstOrNull { it.id == id }
    }

    /** The note on [page] whose icon is at [point], within [reach] points of it, if any. */
    fun noteAt(page: Int, point: Point, reach: Float): NoteThread? = notes[page]?.lastOrNull { thread ->
        val bounds = thread.note.content.bounds
        val across = point.x >= bounds.left - reach && point.x <= bounds.right + reach
        across && point.y >= bounds.top - reach && point.y <= bounds.bottom + reach
    }

    /**
     * Reads the notes of [pages] not read yet, or read from an older [version] of the document than this one, and lets go
     * of those of the other pages.
     */
    suspend fun load(pages: List<Int>, version: Int) {
        val kept = pages.toSet()
        notes.keys.retainAll(kept)
        annotations.keys.retainAll(kept)
        readFrom.keys.retainAll(kept)
        for (page in pages) if (readFrom[page] != version) reload(page, version)
    }

    /** Reads the notes of [page] of the document's [version] now. */
    suspend fun reload(page: Int, version: Int) {
        val all = read(page)
        val threads = NoteThreads.of(page, all).take(MAX_NOTES)
        notes[page] = threads
        annotations[page] = all
        readFrom[page] = version
    }

    private companion object {
        /** More than a page a person reads has. */
        const val MAX_NOTES = 500

        /** None where the page cannot be read: damaged, the engine gone (the renderer reports it), or closed meanwhile. */
        suspend fun annotationsOf(session: DocumentSession, page: Int): List<Annotation> = try {
            session.annotations(PageIndex(page))
        } catch (e: CancellationException) {
            throw e
        } catch (expected: DocumentDamagedException) {
            emptyList()
        } catch (expected: EngineDiedException) {
            emptyList()
        } catch (expected: IllegalStateException) {
            emptyList()
        }
    }
}

/**
 * The notes on the pages of the canvas, read again whenever the document's [version] changes, what opening one does, and
 * how TalkBack names one ([describe]).
 */
class CanvasNotes(
    val notes: DocumentNotes,
    val version: () -> Int,
    val describe: (NoteThread) -> String,
    val onNote: (NoteThread) -> Unit,
)

/** Reads the notes of the visible pages once the view is drawn and stays the same for a moment, as links are read. */
@Composable
internal fun ReadPageNotes(notes: CanvasNotes?, renderer: PageRenderer<ImageBitmap>, visiblePages: State<List<Int>>) {
    LaunchedEffect(notes, renderer) {
        val source = notes ?: return@LaunchedEffect
        // As whenSettled, and again for an edit the page images do not show, such as a reply's text.
        snapshotFlow {
            val version = source.version()
            renderer.generation
            if (renderer.isViewComplete) visiblePages.value to version else null
        }.collectLatest { settled ->
            val (pages, version) = settled ?: return@collectLatest
            delay(NOTES_SETTLED_MS)
            source.notes.load(pages, version)
        }
    }
}

/**
 * The notes of [page], each where the page shows it ([geometry]), to tap, to reach with the keyboard, and for TalkBack, which
 * reads each at its place in the page's text ([order]). They draw nothing but the focus on them: the page image shows the
 * notes as the document draws them. A touch that stops a fling ([touches]) opens none.
 */
@Composable
internal fun PageNotes(page: Int, notes: CanvasNotes, touches: TouchRecord, geometry: () -> PageGeometry, order: (Point) -> Float) {
    val threads = notes.notes.ofPages[page].orEmpty()
    val label = stringResource(R.string.viewer_note_open)
    TapAreas(threads, { it.note.content.bounds }, geometry) { thread ->
        TapArea(notes.describe(thread), label, touches, order(thread.note.content.bounds.middle)) { notes.onNote(thread) }
    }
}

/**
 * [things] of a page over where the page shows them, in their [boundsOf] it, each [content] at least [MIN_TOUCH] wide and
 * high.
 */
@Composable
internal fun <T> TapAreas(things: List<T>, boundsOf: (T) -> Rect, geometry: () -> PageGeometry, content: @Composable (T) -> Unit) {
    if (things.isEmpty()) return
    val least = with(LocalDensity.current) { MIN_TOUCH.roundToPx() }
    val areas by remember(things, geometry, least) {
        derivedStateOf { geometry().let { current -> things.map { touchArea(current.areaOf(boundsOf(it)), least, current) } } }
    }
    Layout(
        content = { for (thing in things) content(thing) },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val placeables = measurables.zip(areas) { thing, area -> thing.measure(Constraints.fixed(area.width, area.height)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            for ((thing, area) in placeables.zip(areas)) if (!area.isEmpty) thing.place(area.left, area.top)
        }
    }
}

internal val Rect.middle: Point get() = Point((left + right) / 2, (top + bottom) / 2)

/** [area] grown around its middle to [least] pixels each way where it is smaller, kept within the page's child. */
internal fun touchArea(area: IntRect, least: Int, geometry: PageGeometry): IntRect {
    if (area.isEmpty) return area
    fun grown(start: Int, end: Int, limit: Int): Pair<Int, Int> {
        val length = max(end - start, min(least, limit))
        val from = ((start + end) / 2f - length / 2f).roundToInt().coerceIn(0, max(0, limit - length))
        return from to from + length
    }
    val (left, right) = grown(area.left, area.right, geometry.clipWidth)
    val (top, bottom) = grown(area.top, area.bottom, geometry.clipHeight)
    return IntRect(left, top, right, bottom)
}

/** Something on a page to tap, said as [description], with [label] for what a tap does; it draws only its focus. */
@Composable
internal fun TapArea(description: String, label: String, touches: TouchRecord, traversal: Float, onTap: () -> Unit) {
    val ring = onPaperColor()
    var focused by remember { mutableStateOf(false) }
    Box(
        Modifier
            .semantics {
                contentDescription = description
                traversalIndex = traversal
            }
            .onFocusChanged { focused = it.isFocused }
            .drawWithContent {
                drawContent()
                if (focused) {
                    val width = FOCUS_RING_WIDTH.toPx()
                    drawRect(ring, Offset(width / 2, width / 2), Size(size.width - width, size.height - width), style = Stroke(width))
                }
            }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(role = Role.Button, onClickLabel = label) { if (!touches.isTouching || !touches.stoppedMotion) onTap() },
    )
}

/** How long the same pages stay on screen before their notes are read, as their text is. */
private const val NOTES_SETTLED_MS = 100L

/** A touch target, as docs/design.md asks for anything to tap. */
internal val MIN_TOUCH = 48.dp
private val FOCUS_RING_WIDTH = 2.dp
