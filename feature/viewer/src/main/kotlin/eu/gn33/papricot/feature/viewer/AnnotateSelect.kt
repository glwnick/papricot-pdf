// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Placement
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.canRestyle
import eu.gn33.papricot.core.model.placed
import eu.gn33.papricot.feature.viewer.canvas.AnnotationPicking
import eu.gn33.papricot.feature.viewer.canvas.AnnotationSelection
import eu.gn33.papricot.feature.viewer.canvas.CanvasErasing
import eu.gn33.papricot.feature.viewer.canvas.CanvasSelecting
import eu.gn33.papricot.feature.viewer.canvas.LiveSelecting
import eu.gn33.papricot.feature.viewer.canvas.MovedAnnotations
import eu.gn33.papricot.feature.viewer.canvas.SelectionChanges
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * The select tool and the eraser of annotate mode (docs/adr/0044-selecting-and-erasing.md): the annotations selected,
 * which are moved, resized, restyled or deleted as one step each, and ink erased whole or in part, through [document]'s
 * file. What is selected follows the document: an undo that takes a selected annotation away takes it out of the
 * selection. Only used on the main thread.
 */
@Stable
internal class AnnotateSelect(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val takes: Takes = Takes.Annotations,
) : SelectionChanges {
    /**
     * What can be selected: annotations, or what is there only until it changes the page, which is text added to it, until the
     * document is saved, and marks for redaction, until they are applied.
     */
    enum class Takes {
        Annotations,
        PageChanges,
        ;

        fun of(annotations: List<Annotation>): List<Annotation> =
            annotations.filter { (it.content.kind in PAGE_CHANGES) == (this == PageChanges) }

        private companion object {
            val PAGE_CHANGES = setOf(AnnotationKind.PageText, AnnotationKind.Redact)
        }
    }

    /** What was selected last, whether it is still there or not. */
    internal var chosen: AnnotationSelection? by mutableStateOf(null)

    /** Edits of the selection being made: meanwhile it stays as the edit leaves it, not as the pages were read. */
    private var editing by mutableIntStateOf(0)

    internal val live = LiveSelecting()

    /** Whether the selection's color and opacity are being chosen. */
    var styling: Boolean by mutableStateOf(false)

    /** The text box whose text is being written again, if any. */
    var editingText: Annotation? by mutableStateOf(null)

    /** What it takes of each page, with what that was taken from: the canvas asks for each frame. */
    private val taken = HashMap<Int, Pair<List<Annotation>, List<Annotation>>>()

    private val annotationsOn: (Int) -> List<Annotation>? = { page ->
        document.contents.notes.annotationsOn(page)?.let { all ->
            val known = taken[page]?.takeIf { it.first === all } ?: (all to takes.of(all)).also { taken[page] = it }
            known.second
        }
    }

    /**
     * What is selected now, as the page was last read; null for nothing, or once it is all gone. While an edit of it is
     * being made, it keeps the box the edit gives it, but still loses what the page no longer has (taken by an undo).
     */
    val selection: AnnotationSelection?
        get() {
            val chosen = chosen ?: return null
            val annotations = annotationsOn(chosen.page) ?: return chosen
            val kept = annotations.filter { it.id in chosen.ids }
            return if (editing > 0 && kept.size == chosen.ids.size) chosen else AnnotationSelection.of(chosen.page, kept)
        }

    /** The annotations selected, as the page was last read. */
    val selected: List<Annotation>
        get() {
            val selection = selection ?: return emptyList()
            return annotationsOn(selection.page).orEmpty().filter { it.id in selection.ids }
        }

    /** Whether the selection can be given another color and opacity: all of it can. */
    val canRestyle: Boolean get() = selected.let { all -> all.isNotEmpty() && all.all { it.content.kind.canRestyle } }

    /** The one text box or note selected, whose text can be written again; null for anything else. */
    val withText: Annotation?
        get() = selected.singleOrNull()?.takeIf { it.content.kind in WITH_TEXT }

    /** What to do, while nothing is selected. */
    @get:StringRes
    val hint: Int? get() = if (selection == null) R.string.viewer_select_hint else null

    /** Whether there is a selection, or one is being moved still. */
    val isActive: Boolean get() = selection != null || live.moved.isNotEmpty()

    /** What the canvas selects with, the selection's [menu] shown by it; with [onlyFrame], what it moves and resizes with. */
    fun selecting(onlyFrame: Boolean = false, menu: @Composable () -> Unit): CanvasSelecting =
        CanvasSelecting(selection, annotationsOn, this, menu, live, onlyFrame)

    /** What the canvas erases with, [width] points across, taking only what it touches of a stroke if [partly]. */
    fun erasing(width: Float, partly: Boolean): CanvasErasing = CanvasErasing(width, partly, annotationsOn) { page, path ->
        erase(page, path, width / 2, partly)
    }

    fun clear() {
        chosen = null
        styling = false
        editingText = null
    }

    /** Selects [selection] in place of what is selected; null for nothing. */
    fun select(selection: AnnotationSelection?) {
        chosen = selection
        styling = false
    }

    /** Makes [edit], which adds an annotation to [page], in the document's scope, and selects what it added. */
    fun add(page: Int, edit: DocumentEdit) {
        clear()
        val made = document.file.startEdit(edit)
        scope.launch {
            try {
                val added = made.await().added
                withAnnotations(
                    page
                ) { all -> all.firstOrNull { it.id == added }?.let { select(AnnotationSelection.of(page, listOf(it))) } }
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, or the page is damaged.
            } catch (expected: IllegalArgumentException) {
                // The engine refused it, and changed nothing.
            }
        }
    }

    override fun tap(page: Int, at: Point, reach: Float, onFrame: Boolean) = withAnnotations(page) { all ->
        val picked = AnnotationPicking.at(all, at, reach)
        val selection = selection
        when {
            picked != null -> if (selection?.ids != listOf(picked.id) || selection.page != page) {
                select(AnnotationSelection.of(page, listOf(picked)))
            }
            !onFrame || selection == null -> select(null)
        }
    }

    override fun lasso(page: Int, corners: List<Point>) = withAnnotations(page) { all ->
        select(AnnotationSelection.of(page, AnnotationPicking.inLasso(all, corners)))
    }

    /**
     * Runs [block] with the annotations of [page] as they are now: at once if they were read, else once they are, so a
     * pointer that lifts before the page's annotations were first read still takes what it touched.
     */
    private fun withAnnotations(page: Int, block: (List<Annotation>) -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            block(takes.of(document.contents.notes.annotationsNow(page, document.changes.steps)))
        }
    }

    /** Moves the selection by [placement]; drawn where it goes until the pages show it there. */
    override fun place(selection: AnnotationSelection, placement: Placement) {
        val contents = annotationsOn(selection.page).orEmpty().filter { it.id in selection.ids }.map { it.content.placed(placement) }
        val shown = MovedAnnotations(selection.page, contents, placement)
        chosen = selection.copy(box = placement.map(selection.box))
        edit(selection.page, during = { live.moved.add(shown) }, after = { live.moved.remove(shown) }) {
            DocumentEdit.MoveAnnotations(PageIndex(selection.page), selection.ids, placement)
        }
    }

    /** Gives the selection [color] and [opacity], where given. */
    fun restyle(color: Int? = null, opacity: Float? = null) {
        val selection = selection ?: return
        edit(selection.page) { DocumentEdit.RestyleAnnotations(PageIndex(selection.page), selection.ids, color, opacity) }
    }

    /** Deletes what is selected. */
    fun delete() {
        val selection = selection ?: return
        clear()
        edit(selection.page) { DocumentEdit.DeleteAnnotations(PageIndex(selection.page), selection.ids) }
    }

    /** Flattens what is selected into its page (docs/adr/0046-outline-stamps-flattening.md): drawn as it is, no longer an annotation. */
    fun flatten() {
        val selection = selection ?: return
        clear()
        edit(selection.page) { DocumentEdit.FlattenAnnotations(PageIndex(selection.page), selection.ids) }
    }

    /** Starts writing the selected text box's text again. */
    fun startEditingText() {
        editingText = withText?.takeIf { it.content.kind != AnnotationKind.Text }
    }

    /** Writes [text] as the text of the text box being edited. */
    fun writeText(text: String) {
        val box = editingText ?: return
        val page = selection?.page ?: return
        editingText = null
        edit(page) { DocumentEdit.ChangeAnnotation(PageIndex(page), box.id, box.content.copy(text = text)) }
    }

    /** Makes the one annotation selected what [change] makes of it. */
    fun rewrite(change: (AnnotationContent) -> AnnotationContent) {
        val page = selection?.page ?: return
        val one = selected.singleOrNull() ?: return
        edit(page) { DocumentEdit.ChangeAnnotation(PageIndex(page), one.id, change(one.content)) }
    }

    /** Erases ink along [path] on [page], reaching [radius] points: in part, or each stroke it touches whole. */
    private fun erase(page: Int, path: List<Point>, radius: Float, partly: Boolean) {
        withAnnotations(page) { all ->
            val taken = AnnotationPicking.inkTouched(all, path, radius)
            when {
                taken.isEmpty() -> Unit
                partly -> edit(page) { DocumentEdit.EraseInk(PageIndex(page), path, radius) }
                else -> edit(page) { DocumentEdit.DeleteAnnotations(PageIndex(page), taken.map { it.id }) }
            }
        }
    }

    /**
     * Makes the edit [make] gives on [page], with [during] run until the pages show it, and the page's annotations read
     * again before the selection follows them.
     */
    private fun edit(page: Int, during: () -> Unit = {}, after: () -> Unit = {}, make: () -> DocumentEdit) {
        val edit = make()
        editing += 1
        during()
        scope.launch {
            try {
                document.file.edit(edit)
                document.contents.notes.reload(page, document.changes.steps)
                document.renderer.awaitView()
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, and the edit goes with the document, or the page is damaged.
            } catch (expected: IllegalArgumentException) {
                // Gone meanwhile, by an undo: the selection follows the document.
            } finally {
                after()
                editing -= 1
            }
        }
    }
}

/** The kinds of annotations whose text can be written again. */
private val WITH_TEXT = setOf(AnnotationKind.FreeText, AnnotationKind.Text, AnnotationKind.PageText)

/** The pages moved: the selection goes with its page, or away with it; what is drawn over the pages for a moment goes. */
internal fun AnnotateSelect.pagesMoved(pages: MovedPages) {
    live.clear()
    live.moved.clear()
    val selection = chosen ?: return
    val page = pages.of(selection.page)
    if (page == null) clear() else chosen = selection.copy(page = page)
}
