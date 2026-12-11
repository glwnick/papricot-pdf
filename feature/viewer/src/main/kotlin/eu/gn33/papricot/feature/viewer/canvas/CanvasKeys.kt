// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope

/**
 * The canvas takes keyboard focus when it appears, so keys reach the viewer even before the reader moves focus (see
 * [documentKeys]); Tab moves it to the bars, which come first in focus order, and back. With a keyboard in use, focus
 * is shown as a line around the canvas, since the document itself is never drawn over otherwise (docs/design.md 3.3),
 * and Enter does what a tap does.
 */
@Composable
internal fun Modifier.keyboardFocus(state: DocumentCanvasState, tap: CanvasTap?, focus: FocusRequester): Modifier {
    var focused by remember { mutableStateOf(false) }
    val ring = MaterialTheme.colorScheme.primary
    val inputMode = LocalInputModeManager.current
    LaunchedEffect(state) { focus.requestFocus() }
    return this
        .drawWithContent {
            drawContent()
            if (focused && inputMode.inputMode == InputMode.Keyboard) {
                val width = FOCUS_RING_WIDTH.toPx()
                drawRect(ring, Offset(width / 2, width / 2), Size(size.width - width, size.height - width), style = Stroke(width))
            }
        }
        .onFocusChanged { focused = it.isFocused }
        .onKeyEvent { event ->
            val enter = tap != null && (event.key == Key.Enter || event.key == Key.NumPadEnter)
            if (enter && event.type == KeyEventType.KeyUp) tap.action()
            enter
        }
        .focusRequester(focus)
        .focusable()
}

/**
 * The document's keys, for the screen that shows the canvas: Page Down and Page Up scroll a screen, Home and End go to
 * the start and the end, and with Ctrl, plus (or equals) and minus zoom in and out and 0 goes back to zoom 1 (ADR
 * 0016), animated in [scope]. They work wherever focus is on that screen (the canvas or a bar), so put this on a
 * container of both; [onMove] runs when a key moves the document, as when a gesture does. While the reader [isTyping]
 * there, Home and End are for their text.
 */
fun Modifier.documentKeys(
    state: DocumentCanvasState,
    scope: CoroutineScope,
    isTyping: () -> Boolean = { false },
    onMove: () -> Unit,
): Modifier = onPreviewKeyEvent { event ->
    val isForText = isTyping() && (event.key == Key.MoveHome || event.key == Key.MoveEnd)
    val move: (() -> Unit)? = when {
        isForText -> null
        event.isCtrlPressed -> zoomKey(event.key, state, scope)
        else -> pageKey(event.key, state)
    }
    // Key down moves, and repeats while the key is held; the key up that follows is used up as well.
    if (move != null && event.type == KeyEventType.KeyDown) {
        onMove()
        move()
    }
    move != null
}

private fun pageKey(key: Key, state: DocumentCanvasState): (() -> Unit)? = when (key) {
    Key.PageDown -> { { state.scrollByScreen(forward = true) } }
    Key.PageUp -> { { state.scrollByScreen(forward = false) } }
    Key.MoveHome -> { { state.scrollToEnd(end = false) } }
    Key.MoveEnd -> { { state.scrollToEnd(end = true) } }
    else -> null
}

private fun zoomKey(key: Key, state: DocumentCanvasState, scope: CoroutineScope): (() -> Unit)? = when (key) {
    Key.Equals, Key.Plus, Key.NumPadAdd -> { { state.zoomStep(scope, ZOOM_STEP) } }
    Key.Minus, Key.NumPadSubtract -> { { state.zoomStep(scope, 1 / ZOOM_STEP) } }
    Key.Zero, Key.NumPad0 -> { { state.resetZoom(scope) } }
    else -> null
}

/** How much one zoom command or key zooms in or out. */
const val ZOOM_STEP: Float = 1.25f

private val FOCUS_RING_WIDTH = 2.dp
