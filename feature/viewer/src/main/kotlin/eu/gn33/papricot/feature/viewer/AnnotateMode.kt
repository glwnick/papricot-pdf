// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.DrawingTool
import eu.gn33.papricot.core.settings.ToolStyle
import eu.gn33.papricot.feature.viewer.canvas.CanvasDrawing
import eu.gn33.papricot.feature.viewer.canvas.Stroke
import eu.gn33.papricot.feature.viewer.canvas.StrokeStyle
import eu.gn33.papricot.feature.viewer.canvas.awaitView
import eu.gn33.papricot.feature.viewer.canvas.strokeBounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/** The tools of annotate mode, with their [icon] and [label], and the [drawing] tool whose style they draw in. */
internal enum class AnnotateTool(val drawing: DrawingTool, @DrawableRes val icon: Int, @StringRes val label: Int) {
    Pen(DrawingTool.Pen, UiR.drawable.ic_ink_pen_24, R.string.viewer_tool_pen),
    Highlighter(DrawingTool.Highlighter, UiR.drawable.ic_ink_highlighter_24, R.string.viewer_tool_highlighter),
}

/** The annotating settings as they are [now], and how to [change] them. */
internal class AnnotatingSource(val now: () -> Annotating, val change: ((Annotating) -> Annotating) -> Unit)

/**
 * How the reader annotates [document] (docs/adr/0038-annotate-mode.md): whether annotate mode [isOn], with which [tool],
 * drawn in the styles and under the author name the [settings] give, which annotate mode changes too. Strokes become ink
 * annotations, made through the document's file one after the other, and drawn over the pages until the pages show them.
 *
 * Only used on the main thread; its state is Compose state the screen reads.
 */
@Stable
internal class AnnotateMode(
    private val document: ShownDocument,
    private val scope: CoroutineScope,
    private val settings: AnnotatingSource,
    on: MutableState<Boolean> = mutableStateOf(false),
    tool: MutableState<AnnotateTool> = mutableStateOf(AnnotateTool.Pen),
    private val onStart: () -> Unit = {},
) {
    var isOn: Boolean by on
        private set

    var tool: AnnotateTool by tool

    /** Strokes made into annotations that the page images do not show yet. */
    private val pending = mutableStateListOf<Stroke>()

    /** Whether the document has an edit to take back, or one taken back to make again. */
    val canUndo: Boolean get() = document.changes.editState.canUndo
    val canRedo: Boolean get() = document.changes.editState.canRedo

    /** Whether only a stylus draws, and fingers scroll and zoom. */
    val stylusOnly: Boolean get() = settings.now().stylusOnly

    /** How the current tool draws. */
    val style: ToolStyle get() = settings.now().styleOf(tool.drawing)

    /** Turns annotate mode on, once editing is allowed: a signed document asks first (docs/adr/0036-saving.md). */
    fun start() {
        onStart()
        document.changes.consent.startEditing { isOn = true }
    }

    /** Back to reading. */
    fun done() {
        isOn = false
    }

    fun setStylusOnly(on: Boolean) = settings.change { it.copy(stylusOnly = on) }

    /** Draws with the current tool in [style] from now on. */
    fun setStyle(style: ToolStyle) {
        val tool = tool.drawing
        settings.change { it.copy(styles = it.styles + (tool to style)) }
    }

    fun undo() = change { document.file.undo() }

    fun redo() = change { document.file.redo() }

    /** What the canvas draws with while annotate mode is on. */
    fun drawing(): CanvasDrawing? {
        if (!isOn) return null
        val style = style
        return CanvasDrawing(StrokeStyle(style.color, style.width, style.opacity), stylusOnly, pending, ::add)
    }

    /** Makes [stroke] an ink annotation; it stays drawn over its page until the page's images show it. */
    private fun add(stroke: Stroke) {
        if (stroke.points.isEmpty()) return
        pending.add(stroke)
        val content = AnnotationContent(
            kind = AnnotationKind.Ink,
            bounds = strokeBounds(stroke.points, stroke.style.width),
            color = stroke.style.color,
            opacity = stroke.style.opacity,
            borderWidth = stroke.style.width,
            author = settings.now().author,
            ink = listOf(stroke.points),
        )
        scope.launch {
            try {
                document.file.edit(DocumentEdit.AddAnnotation(PageIndex(stroke.page), content))
                document.renderer.awaitView()
            } catch (expected: EngineDiedException) {
                // The viewer says so; the stroke goes with the document.
            } finally {
                pending.remove(stroke)
            }
        }
    }

    private fun change(change: suspend () -> Unit) {
        scope.launch {
            try {
                change()
            } catch (expected: EngineDiedException) {
                // The viewer says so.
            } catch (expected: IllegalStateException) {
                // Nothing left to undo or redo: an earlier tap took it already.
            }
        }
    }
}

/** Annotate mode for [document], on again after the activity is recreated if it was on; [onStart] runs as it starts. */
@Composable
internal fun rememberAnnotateMode(
    document: ShownDocument,
    settings: Annotating,
    changeSettings: ((Annotating) -> Annotating) -> Unit,
    onStart: () -> Unit = {},
): AnnotateMode {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(settings)
    val change by rememberUpdatedState(changeSettings)
    val on = rememberSaveable(document) { mutableStateOf(false) }
    val tool = rememberSaveable(document) { mutableStateOf(AnnotateTool.Pen) }
    val starting by rememberUpdatedState(onStart)
    return remember(document, scope) {
        AnnotateMode(document, scope, AnnotatingSource({ current }, { change(it) }), on, tool) { starting() }
    }
}

/** While annotate mode is on, Ctrl+Z undoes, and Ctrl+Shift+Z or Ctrl+Y redoes. */
internal fun Modifier.annotateKeys(mode: AnnotateMode): Modifier = onPreviewKeyEvent { event ->
    val undo = mode.isOn && event.isCtrlPressed && !event.isShiftPressed && event.key == Key.Z
    val redo = mode.isOn && event.isCtrlPressed && (event.key == Key.Y || (event.isShiftPressed && event.key == Key.Z))
    if (event.type == KeyEventType.KeyDown) {
        if (undo) mode.undo()
        if (redo) mode.redo()
    }
    undo || redo
}

/** Back leaves annotate mode, before anything else it would do. */
@Composable
internal fun AnnotateBackHandler(mode: AnnotateMode) {
    BackHandler(enabled = mode.isOn, onBack = mode::done)
}
