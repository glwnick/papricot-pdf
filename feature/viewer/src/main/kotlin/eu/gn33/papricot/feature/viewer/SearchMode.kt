// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.PageMark
import eu.gn33.papricot.feature.viewer.canvas.PageMarks
import eu.gn33.papricot.feature.viewer.canvas.PagePoint
import eu.gn33.papricot.feature.viewer.canvas.PageView
import eu.gn33.papricot.feature.viewer.canvas.showsWhole
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** What the reader typed and chose, which outlives the app's process; the search itself then starts again. */
@Stable
internal class SearchInput(val text: TextFieldState, flags: List<MutableState<Boolean>>) {
    var isOpen: Boolean by flags[0]
    var matchCase: Boolean by flags[1]
    var wholeWords: Boolean by flags[2]

    /** Whether the search took the reader away from where they were, which they can then go back to. */
    var hasMoved: Boolean by flags[3]

    /** Null while there is nothing to look for. Keyboards put spaces after words, which are not meant. */
    val query: SearchQuery?
        get() = text.text.trim().takeIf { isOpen && it.isNotEmpty() }?.let { SearchQuery(it.toString(), matchCase, wholeWords) }

    companion object {
        const val FLAGS = 4
    }
}

/**
 * Searching the document (ADR 0022): while it is open, a bar with what to look for takes the place of the viewer's top bar,
 * and the bars stay. [canvasFocus] gives the document the keyboard's focus, which puts the keyboard on screen away.
 */
@Stable
internal class SearchMode(
    val input: SearchInput,
    val search: DocumentSearch,
    val canvasFocus: FocusRequester,
    private val canvas: DocumentCanvasState,
) {
    val isOpen: Boolean get() = input.isOpen

    val fieldFocus = FocusRequester()

    /** Whether the field has the keyboard's focus. */
    var isTyping: Boolean by mutableStateOf(false)

    /** Whether the field is to take the focus once it is there: when the reader opens the search, not when the screen is made again. */
    var isFieldWanted: Boolean by mutableStateOf(false)

    val marks = PageMarks { page ->
        val results = search.results
        results?.on(page).orEmpty().map { PageMark(it.hit.quads, isCurrent = it.key == results?.current?.key) }
    }

    fun open() {
        if (isOpen) fieldFocus.requestFocus() else isFieldWanted = true
        input.isOpen = true
    }

    fun close() {
        canvasFocus.requestFocus()
        input.isOpen = false
        input.hasMoved = false
        input.text.clearText()
        search.stop()
    }

    fun leaveField() {
        if (isTyping) canvasFocus.requestFocus()
    }

    fun goOn(forward: Boolean) = search.goTo(search.step(forward))

    /** Looks for what the reader asks for from where they are, or were before the search took them to where they still are. */
    suspend fun searchFor(query: SearchQuery?) {
        // Before that, it is not known where they are.
        snapshotFlow { canvas.layout }.filterNotNull().first()
        val place = canvas.readingPlace
        search.search(query, search.start?.takeIf { it.isStill(place) }?.from ?: place, place)
    }

    /**
     * Brings [match] into view with [goTo], unless all of it is, or the search found it while the reader went on reading
     * elsewhere: then it waits until they ask for it.
     */
    fun show(match: MatchToShow, goTo: (page: Int, view: PageView) -> Unit) {
        val area = match.found.hit.bounds
        val page = match.found.page
        val isInView = canvas.showsWhole(page, area)
        val start = search.start
        if (match.isFirst && start?.isStill(canvas.readingPlace) == false) {
            if (!isInView) search.unseen = match.found
            return
        }
        if (!isInView) goTo(page, PageView.Around(area))
        val from = if (match.isFirst) start?.from else null
        search.start = SearchStart(from ?: PagePoint(page, area.top), canvas.readingPlace)
    }
}

/** Goes to matches with [goTo], the first time with a way back to where the reader was. */
@Composable
internal fun rememberSearchMode(
    document: ShownDocument,
    canvas: DocumentCanvasState,
    wayBack: WayBack,
    goTo: (page: Int, view: PageView) -> Unit,
): SearchMode {
    val text = rememberSaveable(document, saver = TextFieldState.Saver) { TextFieldState() }
    val flags = List(SearchInput.FLAGS) { rememberSaveable(document) { mutableStateOf(false) } }
    val mode = remember(document, canvas, text) { SearchMode(SearchInput(text, flags), document.contents.search, FocusRequester(), canvas) }
    val currentGoTo by rememberUpdatedState(goTo)
    LaunchedEffect(mode) {
        snapshotFlow { mode.input.query }.collectLatest { query ->
            mode.searchFor(query)
            if (query != null) OpenTrace.section(TRACE_SEARCH) { mode.search.awaitFirstResults(query) }
        }
    }
    LaunchedEffect(mode) {
        snapshotFlow { mode.search.toShow }.filterNotNull().collect { match ->
            mode.search.toShow = null
            mode.show(match) { page, view ->
                if (!mode.input.hasMoved) wayBack.leave(canvas)
                mode.input.hasMoved = true
                currentGoTo(page, view)
            }
        }
    }
    return mode
}

private suspend fun DocumentSearch.awaitFirstResults(query: SearchQuery) {
    snapshotFlow {
        results?.takeIf { it.query == query }?.run { count > 0 || progress != SearchResults.Progress.Searching }
    }.first { it == true }
}

/** Trace section from a change of what to look for to its first results (ADR 0022). */
private const val TRACE_SEARCH = "Papricot.search"

/** Back closes the search. */
@Composable
internal fun SearchBackHandler(mode: SearchMode, onClose: () -> Unit) = BackHandler(enabled = mode.isOpen, onBack = onClose)

/**
 * The keys of searching, for the screen that shows the document: Ctrl+F opens it, F3 goes to the next match and with Shift to
 * the previous one, as Enter does in the field, and Escape closes it.
 */
internal fun Modifier.searchKeys(mode: SearchMode, onClose: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    val action = event.searchAction(mode, onClose)
    if (action != null && event.type == KeyEventType.KeyDown) action()
    action != null
}

private fun KeyEvent.searchAction(mode: SearchMode, onClose: () -> Unit): (() -> Unit)? = when {
    key == Key.F && isCtrlPressed -> mode::open
    !mode.isOpen -> null
    key == Key.Escape -> onClose
    key == Key.F3 || mode.isTyping && (key == Key.Enter || key == Key.NumPadEnter) -> { { mode.goOn(forward = !isShiftPressed) } }
    else -> null
}
