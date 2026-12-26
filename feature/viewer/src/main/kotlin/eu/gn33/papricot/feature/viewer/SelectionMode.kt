// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ClipData
import android.content.Context
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.SelectedText
import eu.gn33.papricot.feature.viewer.canvas.TextEdge
import eu.gn33.papricot.feature.viewer.canvas.TextSelection
import eu.gn33.papricot.feature.viewer.canvas.TextStep
import eu.gn33.papricot.feature.viewer.canvas.bringIntoView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the reader can do with the text they selected (ADR 0023). */
@Stable
internal class SelectionMode(
    val selection: TextSelection,
    private val document: ShownDocument,
    val context: Context,
    private val clipboard: Clipboard,
    private val scope: CoroutineScope,
    private val messages: SnackbarHostState,
) {
    private val reader = SelectedTextReader(selection.source)
    private var working: Job? = null

    val isActive: Boolean get() = selection.selected != null

    val isAll: Boolean get() = selection.selected == SelectedText.all(document.pageCount)

    fun clear() = selection.select(null)

    fun selectAll() = selection.select(SelectedText.all(document.pageCount))

    /** One move at a time, each from where the last one left the selection. */
    private val keyMoves = Mutex()

    /** Moves the end of the selection that keys move ([TextSelection.moveEnd]), then [show]s where it is now. */
    fun moveEnd(step: TextStep, forward: Boolean, show: (page: Int, edge: TextEdge) -> Unit) {
        scope.launch {
            keyMoves.withLock {
                selection.moveEnd(
                    step,
                    forward,
                    document.pageCount
                )?.let { (page, edge) -> show(page, edge) }
            }
        }
    }

    fun copy() = withText(MAX_COPIED) { text ->
        clipboard.setClipEntry(ClipData.newPlainText(null, text).toClipEntry())
        clear()
        // Android 13 and newer say it themselves.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) say(R.string.viewer_selection_copied)
    }

    fun share() = withText(MAX_SENT) { if (!context.share(it)) say(R.string.viewer_selection_no_app) }

    fun send(app: TextApp) = withText(MAX_SENT) { if (!context.send(it, app)) say(R.string.viewer_selection_no_app) }

    /** Once the text is read, which takes long only for very many pages, unless the reader selects something else meanwhile. */
    private fun withText(maxLength: Int, action: suspend (String) -> Unit) {
        val selected = selection.selected ?: return
        working?.cancel()
        working = scope.launch {
            val text = whileSelected(selected) { reader.read(selected, maxLength) }
            when {
                text == null -> say(R.string.viewer_selection_too_long)
                text.isBlank() -> say(R.string.viewer_selection_empty)
                else -> action(text)
            }
        }
    }

    /** What [read] returns; ends the coroutine if [selected] is no longer what is selected. */
    private suspend fun <T> whileSelected(selected: SelectedText, read: suspend () -> T): T = coroutineScope {
        val whole = this
        val watching = launch {
            snapshotFlow { selection.selected }.first { it != selected }
            whole.cancel()
        }
        val telling = launch {
            delay(TELL_AFTER_MS)
            say(R.string.viewer_selection_reading, SnackbarDuration.Indefinite)
        }
        read().also {
            watching.cancel()
            telling.cancel()
        }
    }

    private suspend fun say(message: Int, duration: SnackbarDuration = SnackbarDuration.Short) {
        messages.currentSnackbarData?.dismiss()
        messages.showSnackbar(context.getString(message), duration = duration)
    }

    private companion object {
        /**
         * Android hands texts between apps in transactions of at most 1 MB, two bytes a letter; what is sent to an app to open
         * it travels twice, and more than once at a time. The second is what Android's own text fields send.
         */
        const val MAX_COPIED = 250_000
        const val MAX_SENT = 100_000
        const val TELL_AFTER_MS = 500L
    }
}

@Composable
internal fun rememberSelectionMode(document: ShownDocument, messages: SnackbarHostState): SelectionMode {
    val source = document.contents.texts
    // Once pages moved, their texts are read anew, and nothing is selected in them.
    val saver = TextSelection.saver(source, document.pageCount).whilePagesStay(document)
    val selection = rememberSaveable(document, source, saver = saver) { TextSelection(source) }
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return remember(selection, document, context, clipboard, scope, messages) {
        SelectionMode(selection, document, context, clipboard, scope, messages)
    }
}

/** Back gives the [selection] up first, then closes the [search]. */
@Composable
internal fun BackHandlers(search: SearchMode, closeSearch: () -> Unit, selection: SelectionMode) {
    // The handler composed last is asked first.
    SearchBackHandler(search, closeSearch)
    BackHandler(enabled = selection.isActive, onBack = selection::clear)
}

/**
 * The keys of selecting text, for the screen that shows the document, as in any text: Ctrl+A selects all of it, Ctrl+C copies
 * what is selected, Escape gives it up, and Shift with the arrow keys moves an end of it by a letter, with Ctrl by a word, or
 * by a line, which then comes into view on the [canvas]. While the reader [isTyping], they are for their text.
 */
@Composable
internal fun Modifier.selectionKeys(mode: SelectionMode, canvas: DocumentCanvasState, isTyping: () -> Boolean): Modifier {
    val room = with(LocalDensity.current) { SELECTION_EDGE_ROOM.toPx() }
    val show = { page: Int, edge: TextEdge -> canvas.bringIntoView(page, edge.bounds, room) }
    return selectionKeys(mode, isTyping, show)
}

private fun Modifier.selectionKeys(
    mode: SelectionMode,
    isTyping: () -> Boolean,
    show: (page: Int, edge: TextEdge) -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    val action = if (isTyping()) null else event.selectionAction(mode) ?: event.moveAction(mode, show)
    if (action != null && event.type == KeyEventType.KeyDown) action()
    action != null
}

private fun KeyEvent.selectionAction(mode: SelectionMode): (() -> Unit)? = when {
    isCtrlPressed && key == Key.A -> mode::selectAll
    !mode.isActive -> null
    isCtrlPressed && (key == Key.C || key == Key.Insert) -> mode::copy
    key == Key.Escape -> mode::clear
    else -> null
}

private fun KeyEvent.moveAction(mode: SelectionMode, show: (page: Int, edge: TextEdge) -> Unit): (() -> Unit)? {
    if (!mode.isActive || !isShiftPressed) return null
    val letterOrWord = if (isCtrlPressed) TextStep.Word else TextStep.Letter
    val (step, forward) = when (key) {
        Key.DirectionRight -> letterOrWord to true
        Key.DirectionLeft -> letterOrWord to false
        Key.DirectionDown -> TextStep.Line to true
        Key.DirectionUp -> TextStep.Line to false
        else -> return null
    }
    return { mode.moveEnd(step, forward, show) }
}

/** Around an end of the selection that keys move into view, for its handle. */
private val SELECTION_EDGE_ROOM = 48.dp
