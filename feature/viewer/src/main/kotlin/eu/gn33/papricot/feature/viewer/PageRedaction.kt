// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEdit.RedactionArea
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.feature.viewer.canvas.CanvasMarking
import eu.gn33.papricot.feature.viewer.canvas.CanvasShaping
import eu.gn33.papricot.feature.viewer.canvas.CanvasStamps
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.DrawnShape
import eu.gn33.papricot.feature.viewer.canvas.MarkedText
import eu.gn33.papricot.feature.viewer.canvas.PageText
import eu.gn33.papricot.feature.viewer.canvas.PageView
import eu.gn33.papricot.feature.viewer.canvas.PendingDrawings
import eu.gn33.papricot.feature.viewer.canvas.ShapeDraft
import eu.gn33.papricot.feature.viewer.canvas.ShapeKind
import eu.gn33.papricot.feature.viewer.canvas.ShapeStyle
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import kotlinx.coroutines.awaitAll

/** What the reader is asked while they redact. */
internal enum class RedactionDialog {
    /** What to look for, and which of it to mark. */
    Find,

    /** Which pages to mark whole. */
    Pages,

    /** Whether to take out what is marked. */
    Apply,
}

/**
 * Taking things out of [document] for good (docs/adr/0080-redaction.md): they are marked, by dragging over text, around an
 * area, by finding them or by whole pages, looked through one by one, and taken out together. What the reader is [asking]
 * survives the activity; [change] makes changes.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class PageRedaction(
    val document: ShownDocument,
    asking: MutableState<RedactionDialog?>,
    private val change: (suspend () -> Unit) -> Unit,
) {
    var asking: RedactionDialog? by asking

    private val marks = document.contents.redactions

    /** Marks made that the pages do not show yet. */
    private val pendingTexts = mutableStateListOf<MarkedText>()
    private val pendingAreas = mutableStateListOf<DrawnShape>()

    /** Every mark of the document, as far as it was read. */
    val list: DocumentAnnotationList get() = marks.list

    /** What finds things to mark. */
    val finder: RedactionFinder get() = marks.finder

    private var lastGoneTo: String? by mutableStateOf(null)

    /** Which of the marks in the [list] the reader went to; null before they did, or once it is gone. */
    val currentIndex: Int? get() = list.rows.indexOfFirst { it.key == lastGoneTo }.takeIf { it >= 0 }

    fun pending(): PendingDrawings = PendingDrawings(marks = pendingTexts, shapes = pendingAreas)

    /** What marks the text a pointer passes over. */
    fun marking(): CanvasMarking = CanvasMarking(AnnotationKind.Redact, MARK, document.contents.texts) { marked ->
        pendingTexts.add(marked)
        mark(listOf(RedactionArea(PageIndex(marked.page), marked.quads))) { pendingTexts.remove(marked) }
    }

    /** What marks the area a pointer is dragged across. */
    fun shaping(): CanvasShaping = CanvasShaping(ShapeKind.Rectangle, FRAME, ShapeDraft()) { shape ->
        val area = shape.area()
        if (area.width >= SMALLEST && area.height >= SMALLEST) {
            pendingAreas.add(shape)
            mark(listOf(RedactionArea(PageIndex(shape.page), listOf(Quad.of(area))))) { pendingAreas.remove(shape) }
        }
    }

    /** Marks every one of [areas]; [then] runs once the pages show it, or it was not made. */
    fun mark(areas: List<RedactionArea>, then: () -> Unit) {
        // Started at once, so all are made even if the screen goes away meanwhile.
        val made = inEdits(areas).map { document.file.startEdit(DocumentEdit.MarkForRedaction(it)) }
        change {
            try {
                val _ = made.awaitAll()
                document.renderer.awaitView()
            } finally {
                then()
            }
        }
    }

    /** Takes out what is marked, as [edit] says; [then] runs once that is done or refused, and [told] if something was. */
    fun apply(edit: DocumentEdit.ApplyRedactions, then: () -> Unit, told: suspend () -> Unit) {
        val made = document.file.startEdit(edit)
        change {
            val isDone = try {
                made.await().changedAnything
            } finally {
                then()
            }
            if (isDone) told()
        }
    }

    /** Goes to the next mark, or the one before, around the ends of the document; the first time, from the page [canvas] shows. */
    fun goOn(canvas: DocumentCanvasState, forward: Boolean) {
        val rows = list.rows
        if (rows.isEmpty()) return
        val last = currentIndex
        val next = when {
            last != null -> (last + if (forward) 1 else -1).mod(rows.size)
            forward -> rows.indexOfFirst { it.page >= canvas.currentPage }.coerceAtLeast(0)
            else -> rows.indexOfLast { it.page <= canvas.currentPage }.let { if (it < 0) rows.lastIndex else it }
        }
        val row = rows[next]
        lastGoneTo = row.key
        canvas.goTo(row.page, PageView.Around(row.bounds))
        list.mark(row)
    }

    /** The marks on the pages, named by what they cover; a tap on one calls [onMark]. */
    fun marksToTap(onMark: (page: Int, mark: Annotation) -> Unit): CanvasStamps = CanvasStamps(
        document.contents.notes,
        describe = { page, mark ->
            val words = wordsUnder(page, mark.content.quads.map { it.bounds }.ifEmpty { listOf(mark.content.bounds) })
            if (words.isEmpty()) {
                stringResource(R.string.viewer_redact_mark)
            } else {
                stringResource(R.string.viewer_redact_mark_on, words)
            }
        },
        onMark,
        AnnotationKind.Redact,
    )

    /** The words of [page] under [areas], for whoever does not see what a mark covers; none until they are read. */
    @Composable
    fun wordsUnder(page: Int, areas: List<Rect>): String {
        val texts = document.contents.texts
        val words by produceState("", texts, page, areas) { value = texts.textOf(page)?.wordsUnder(areas).orEmpty() }
        return words
    }

    companion object {
        /** As MuPDF draws a mark that was not applied: a red frame one point wide. */
        private const val RED = 0xFF0000
        private val MARK = StrokeStyle(RED, 1f, 1f)
        private val FRAME = ShapeStyle(RED, 1f, opacity = 1f)

        /** Narrower than any letter: a pointer that hardly moved. */
        private const val SMALLEST = 2f

        /** [areas] in as many edits as they need. */
        fun inEdits(areas: List<RedactionArea>): List<List<RedactionArea>> {
            val edits = mutableListOf<MutableList<RedactionArea>>()
            var parts = 0
            for (area in areas) {
                if (edits.isEmpty() || parts + area.parts > DocumentEdit.MAX_MARKED_PARTS) {
                    edits += mutableListOf<RedactionArea>()
                    parts = 0
                }
                edits.last() += area
                parts += area.parts
            }
            return edits
        }
    }
}

private fun DrawnShape.area(): Rect =
    Rect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })

/** The text under [areas], line by line, as much of it as is worth hearing. */
internal fun PageText.wordsUnder(areas: List<Rect>): String {
    val found = StringBuilder()
    var start = 0
    for (line in text.split('\n')) {
        val end = start + line.length
        if (areas(start, end).any { quad -> areas.any { it.meets(quad.bounds) } }) {
            if (found.isNotEmpty()) found.append(' ')
            for (index in start until end) if (areas(index, index + 1).any { it.isIn(areas) }) found.append(text[index])
        }
        if (found.length >= MAX_SPOKEN) return found.substring(0, MAX_SPOKEN).trim() + "…"
        start = end + 1
    }
    return found.trim().toString()
}

private fun Rect.meets(other: Rect) = left < other.right && other.left < right && top < other.bottom && other.top < bottom

private fun Quad.isIn(areas: List<Rect>): Boolean {
    val x = (bounds.left + bounds.right) / 2
    val y = (bounds.top + bounds.bottom) / 2
    return areas.any { x in it.left..it.right && y in it.top..it.bottom }
}

private const val MAX_SPOKEN = 200
