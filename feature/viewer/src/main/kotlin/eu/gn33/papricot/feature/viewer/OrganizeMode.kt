// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalResources
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What the reader holds while they organize pages: whether the mode is [on], the ids of the pages [selected], and whether
 * the app is [askingWhere] those go.
 */
internal class OrganizeProgress(
    val on: MutableState<Boolean> = mutableStateOf(false),
    val selected: MutableState<Set<Int>> = mutableStateOf(emptySet()),
    val askingWhere: MutableState<Boolean> = mutableStateOf(false),
)

/**
 * The pages selected of those [now] in the document, by their ids, so that a page stays selected wherever it goes; it
 * holds them in [chosen].
 */
@Stable
internal class PageSelection(private val now: () -> PageIds, chosen: MutableState<Set<Int>>) {
    private var ids: Set<Int> by chosen

    /** The pages selected, as they come in the document. */
    val pages: List<Int> by derivedStateOf { ids.mapNotNull(now()::pageOf).sorted() }

    val isEmpty: Boolean get() = pages.isEmpty()

    operator fun contains(page: Int): Boolean = now().idOf(page) in ids

    /** Selects [page], or no longer. */
    fun toggle(page: Int) {
        val id = now().idOf(page)
        ids = if (id in ids) ids - id else ids + id
    }

    fun select(page: Int) {
        ids = ids + now().idOf(page)
    }

    fun selectAll() = setTo((0 until now().pageCount).toList())

    fun setTo(pages: List<Int>) {
        ids = pages.mapTo(LinkedHashSet(), now()::idOf)
    }

    fun clear() {
        ids = emptySet()
    }
}

/** Where organizing tells the reader what was done: in [messages], in the words of [resources]. */
internal class OrganizeWords(val messages: SnackbarHostState, val resources: Resources)

/**
 * How the reader organizes the pages of [document] (docs/adr/0066-organizing-pages.md): whether the mode [isOn], the
 * [selection] of pages, and moving, turning, copying and deleting them.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class OrganizeMode(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val words: OrganizeWords,
    progress: OrganizeProgress = OrganizeProgress(),
    private val onStart: () -> Unit = {},
) {
    var isOn: Boolean by progress.on
        private set

    /** The pages selected. */
    val selection = PageSelection(document.changes::pageIds, progress.selected)

    private val selected: List<Int> get() = selection.pages

    /** Which page is which now. */
    val pageIds: PageIds get() = document.changes.pageIds

    val pageCount: Int get() = pageIds.pageCount

    /** Whether the reader is asked where the pages selected go. */
    var askingWhere: Boolean by progress.askingWhere
        private set

    /** What was just done, for TalkBack to say, as the pages show it only to the eye. */
    var said: String by mutableStateOf("")
        private set

    val canUndo: Boolean get() = document.changes.editState.canUndo
    val canRedo: Boolean get() = document.changes.editState.canRedo

    /** A document keeps at least one page. */
    val canDelete: Boolean get() = selected.size in 1 until pageCount
    val canDuplicate: Boolean get() = selected.isNotEmpty() && pageCount + selected.size <= DocumentEdit.MAX_PAGES
    val canMove: Boolean get() = selected.size in 1 until pageCount

    /** Turns the mode on, once changing the pages is allowed: it breaks the signatures of a signed document. */
    fun start() = document.changes.consent.startChangingPages {
        onStart()
        said = ""
        isOn = true
    }

    /** Back to reading. */
    fun done() {
        askingWhere = false
        document.insertion.cancel()
        // Or the next visit would begin with what went wrong in this one.
        document.insertion.told()
        selection.clear()
        isOn = false
    }

    /** Turns the pages selected by [quarterTurns] to the right. */
    fun rotate(quarterTurns: Int) {
        val pages = selected
        if (pages.isEmpty()) return
        make(DocumentEdit.RotatePages(pages.map(::PageIndex), quarterTurns)) { say(R.plurals.viewer_pages_turned, pages.size) }
    }

    /** Copies the pages selected after the last of them; the copies are selected then, as they are what is moved next. */
    fun duplicate() {
        val pages = selected
        if (!canDuplicate) return
        make(DocumentEdit.DuplicatePages(pages.map(::PageIndex))) { result ->
            val now = document.changes.pageIds
            val order = result.pages?.order?.takeIf { it.pageCount == now.pageCount }
            if (order != null) selection.setTo(order.added())
            say(R.plurals.viewer_pages_duplicated, pages.size)
        }
    }

    /** Selects the pages [inserted], by their ids, as they are what is moved next, and returns the first of them. */
    fun showInserted(inserted: List<Int>): Int? {
        val pages = inserted.mapNotNull(pageIds::pageOf)
        document.insertion.told()
        if (pages.isEmpty()) return null
        selection.setTo(pages)
        say(R.plurals.viewer_pages_inserted, pages.size)
        return pages.min()
    }

    /** Deletes the pages selected, which the reader can take back from the message that says so. */
    fun delete() {
        val pages = selected
        if (!canDelete) return
        make(DocumentEdit.DeletePages(pages.map(::PageIndex))) {
            val deleted = words.resources.getQuantityString(R.plurals.viewer_pages_deleted, pages.size, pages.size)
            val _ = offerUndo(document.file, words.messages, words.resources, deleted)
        }
    }

    /** Asks where the pages selected go. */
    fun askWhere() {
        askingWhere = canMove
    }

    fun stopAsking() {
        askingWhere = false
    }

    /** Moves [pages], in the order they have, before the page now at [before], or to the end if that is how many there are. */
    fun move(pages: List<Int>, before: Int) {
        askingWhere = false
        if (pages.isEmpty() || staysPut(pages, before)) return
        make(DocumentEdit.MovePages(pages.sorted().map(::PageIndex), before)) { result ->
            val first = result.pages?.order?.placeOf(PageIndex(pages.min())) ?: return@make
            said = words.resources.getQuantityString(R.plurals.viewer_pages_moved, pages.size, pages.size, first.value + 1)
        }
    }

    fun undo() = change { document.file.undo() }

    fun redo() = change { document.file.redo() }

    private fun say(words: Int, count: Int) {
        said = this.words.resources.getQuantityString(words, count, count)
    }

    private fun make(edit: DocumentEdit, then: suspend (EditResult) -> Unit) = change {
        // The same words again would not be said again.
        said = ""
        val result = document.file.edit(edit)
        if (result.changedAnything) then(result)
    }

    private fun change(change: suspend () -> Unit) {
        val _ = scope.launch {
            try {
                change()
            } catch (expected: EngineException) {
                // The viewer says so: the engine stopped, or the document is damaged.
            } catch (expected: IllegalStateException) {
                // Nothing left to undo or redo: an earlier tap took it already.
            }
        }
    }
}

/** The places of the pages this order added. */
private fun PageOrder.added(): List<Int> = (0 until pageCount).filter { originOf(PageIndex(it)) == null }

/** Whether [pages] are already where moving them before [before] puts them: side by side, with [before] at either end or among them. */
internal fun staysPut(pages: List<Int>, before: Int): Boolean {
    val first = pages.min()
    val last = pages.max()
    return last - first + 1 == pages.size && before in first..last + 1
}

/** Organizing the pages of [document], telling the reader in [messages]; [onStart] runs as it starts. The selection survives rotation. */
@Composable
internal fun rememberOrganizeMode(document: ShownDocument, messages: SnackbarHostState, onStart: () -> Unit): OrganizeMode {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val starting by rememberUpdatedState(onStart)
    val on = rememberModeOn(document) { changingPagesAllowed }
    val selected = rememberSaveable(document, saver = SelectedPages.whilePagesStay(document)) { mutableStateOf(emptySet()) }
    val asking = rememberSaveable(document) { mutableStateOf(false) }
    return remember(document, scope, messages, resources) {
        OrganizeMode(document, scope, OrganizeWords(messages, resources), OrganizeProgress(on, selected, asking)) { starting() }
    }
}

private val SelectedPages = Saver<MutableState<Set<Int>>, IntArray>(
    save = { it.value.toIntArray() },
    restore = { mutableStateOf(it.toCollection(LinkedHashSet())) },
)

/** Back gives up the selection first, then leaves the mode. */
@Composable
internal fun OrganizeBackHandler(mode: OrganizeMode) {
    BackHandler(enabled = mode.isOn) { if (mode.selection.isEmpty) mode.done() else mode.selection.clear() }
}

/**
 * The keys of organize [mode]: Ctrl+A selects every page, Delete deletes those selected, Ctrl+D copies them, Ctrl+Z and
 * Ctrl+Y undo and redo, and Escape gives up the selection. Space or Enter on a page selects it.
 */
internal fun Modifier.organizeKeys(mode: OrganizeMode): Modifier = onPreviewKeyEvent { event ->
    val command = organizeCommandOf(event, mode)
    if (command != null && event.type == KeyEventType.KeyDown) command()
    command != null
}

private fun organizeCommandOf(event: KeyEvent, mode: OrganizeMode): (() -> Unit)? =
    if (event.isCtrlPressed) {
        when (event.key) {
            Key.A -> mode.selection::selectAll
            Key.D -> mode::duplicate
            Key.Y -> mode::redo
            Key.Z -> if (event.isShiftPressed) mode::redo else mode::undo
            else -> null
        }
    } else {
        when (event.key) {
            Key.Delete, Key.Backspace -> mode::delete
            Key.Escape -> if (mode.selection.isEmpty) null else mode.selection::clear
            else -> null
        }
    }
