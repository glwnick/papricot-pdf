// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.max
import kotlin.math.min

/** Test tag of a field over a page, with its widget's id: `form_field_12`. */
fun formFieldTag(id: WidgetId): String = "form_field_${id.value}"

/**
 * The form fields on the pages of a document (docs/adr/0050-fill-mode.md): read from the session as the pages come on
 * screen while the form is shown, and again once an edit changed a page (its version, given to [load]), shown as they
 * were until then. Only used on the main thread.
 */
@Stable
class DocumentFields internal constructor(private val read: suspend (page: Int) -> List<FormWidget>) {
    internal constructor(session: DocumentSession) : this({ page -> widgetsOf(session, page) })

    private val widgets = mutableStateMapOf<Int, List<FormWidget>>()

    /** The version of its page each page's widgets were read from. */
    private val readFrom = HashMap<Int, Int>()

    /** The widgets of each page read, by page, in the page's order. */
    val ofPages: Map<Int, List<FormWidget>> get() = widgets

    /** The widgets of [page] as they are in its [version]: the ones kept, or else read now. */
    suspend fun on(page: Int, version: Int): List<FormWidget> = widgets[page]?.takeIf { readFrom[page] == version } ?: read(page)

    /** The widget [id] on [page] as last read; null while the page was not read, or once it has no such widget. */
    fun widget(page: Int, id: WidgetId): FormWidget? = widgets[page]?.firstOrNull { it.id == id }

    /** Reads [page]'s widgets again, from its [version], if they are kept; the other pages' stay as they are. */
    suspend fun reload(page: Int, version: Int) {
        if (page !in widgets || readFrom[page] == version) return
        val read = read(page)
        // Let go of meanwhile, as the page left the screen.
        if (page !in widgets) return
        widgets[page] = read
        readFrom[page] = version
    }

    /** Reads the widgets of [pages] not read yet, or read from an older version than [versionOf] says, and lets go of the others'. */
    suspend fun load(pages: List<Int>, versionOf: (Int) -> Int) {
        val kept = pages.toSet()
        widgets.keys.retainAll(kept)
        readFrom.keys.retainAll(kept)
        for (page in pages) {
            val version = versionOf(page)
            if (readFrom[page] != version) {
                widgets[page] = read(page)
                readFrom[page] = version
            }
        }
    }

    private companion object {
        /** None where the page cannot be read: damaged, the engine gone (the renderer reports it), or closed meanwhile. */
        suspend fun widgetsOf(session: DocumentSession, page: Int): List<FormWidget> = try {
            session.formWidgets(PageIndex(page))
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
 * The form fields on the pages of the canvas while the form is shown: [fields], read again when the [version] of their
 * page changes; what a tap on a fillable one does ([onField]), what TalkBack says of one ([speech]), and which the reader
 * is at ([place]). [onFocus] runs when a field gets the keyboard's focus.
 */
class CanvasFields(
    val fields: DocumentFields,
    val version: (page: Int) -> Int,
    val speech: FieldNames,
    val place: FieldInUse,
    val onField: (page: Int, widget: FormWidget) -> Unit,
    val onFocus: (page: Int, widget: FormWidget) -> Unit,
)

/**
 * How TalkBack names a field ([describe]) and says what it holds ([stateOf], null for a button, which says whether it is
 * on).
 */
class FieldNames(val describe: (FormWidget) -> String, val stateOf: (FormWidget) -> String?)

/**
 * The widget [open] is being filled in, so it is not marked; the one the reader is [at] is ringed, and takes the
 * keyboard's focus while a keyboard is in use, if the focus is on the pages ([isOnPages]) rather than on a bar.
 */
class FieldInUse(val open: WidgetId?, val at: WidgetId?, val isOnPages: () -> Boolean)

/** Reads the fields of the visible pages once the view is drawn and stays the same for a moment, as notes are read. */
@Composable
internal fun ReadPageFields(fields: CanvasFields?, renderer: PageRenderer<ImageBitmap>, visiblePages: State<List<Int>>) {
    LaunchedEffect(fields?.fields, renderer) {
        val source = fields ?: return@LaunchedEffect
        snapshotFlow {
            val pages = visiblePages.value
            // Read here, so a change to one of them reads the pages again.
            val versions = pages.map(source.version)
            if (renderer.isViewComplete) pages to versions else null
        }.collectLatest { settled ->
            val (pages, versions) = settled ?: return@collectLatest
            delay(FIELDS_SETTLED_MS)
            val byPage = pages.zip(versions).toMap()
            source.fields.load(pages) { byPage.getValue(it) }
        }
    }
}

/**
 * The fields of [page] to fill in or sign, each where the page shows it ([geometry]), marked with a soft fill in the color that
 * reads on the paper, and at least [MIN_TOUCH] wide and high around it, to tap, to reach with the keyboard, and for
 * TalkBack, which reads each at its place in the page's text ([order]). A touch that stops a fling ([touches]) opens none.
 */
@Composable
internal fun PageFields(page: Int, fields: CanvasFields, touches: TouchRecord, geometry: () -> PageGeometry, order: (Point) -> Float) {
    val widgets = fields.fields.ofPages[page].orEmpty().filter { it.isFillable || it.isSignable }
    if (widgets.isEmpty()) return
    val least = with(LocalDensity.current) { MIN_TOUCH.roundToPx() }
    val areas by remember(widgets, geometry, least) {
        derivedStateOf {
            val current = geometry()
            val shown = widgets.map { current.areaOf(it.bounds) }
            shown.zip(apart(shown, shown.map { touchArea(it, least, current) }))
        }
    }
    Layout(
        content = {
            for ((index, widget) in widgets.withIndex()) {
                val bounds = widget.bounds
                val traversal = order(Point((bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2))
                FieldArea(page, widget, fields, touches, traversal) { areas.getOrNull(index) }
            }
        },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val placeables = measurables.zip(areas) { field, (_, touch) -> field.measure(Constraints.fixed(touch.width, touch.height)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            for ((field, area) in placeables.zip(areas)) if (!area.second.isEmpty) field.place(area.second.left, area.second.top)
        }
    }
}

/**
 * One field to tap: its touch area, marked where the [widget] itself is ([areas]: the widget's and the touch area's, in
 * the page's child) unless it is open, and ringed while the reader is at it or it has the keyboard's focus.
 */
@Composable
private fun FieldArea(
    page: Int,
    widget: FormWidget,
    fields: CanvasFields,
    touches: TouchRecord,
    traversal: Float,
    areas: () -> Pair<IntRect, IntRect>?,
) {
    val description = fields.speech.describe(widget)
    val state = fields.speech.stateOf(widget)
    val mark = onPaperColor()
    val open = fields.place.open == widget.id
    val isAt = fields.place.at == widget.id && !open
    var focused by remember { mutableStateOf(false) }
    val focus = rememberFocusOf(isAt, fields.place)
    Box(
        Modifier
            .testTag(formFieldTag(widget.id))
            .semantics {
                contentDescription = description
                if (state != null) stateDescription = state
                when (widget.kind) {
                    FieldKind.Checkbox -> toggleableState = ToggleableState(widget.isOn)
                    FieldKind.RadioButton -> selected = widget.isOn
                    else -> Unit
                }
                traversalIndex = traversal
            }
            .onFocusChanged {
                focused = it.isFocused
                if (focused) fields.onFocus(page, widget)
            }
            .focusRequester(focus)
            .drawWithContent {
                areas()?.let { (area, touch) -> drawField(area.translate(-touch.left, -touch.top), mark, filled = !open, focused || isAt) }
            }
            .pointerHoverIcon(if (widget.kind == FieldKind.Text) PointerIcon.Text else PointerIcon.Hand)
            .clickable(role = roleOf(widget.kind)) { if (!touches.isTouching || !touches.stoppedMotion) fields.onField(page, widget) },
    )
}

/** Gives a field the keyboard's focus once the reader [isAt] it, as [place] says: with a keyboard in use, and on the pages. */
@Composable
private fun rememberFocusOf(isAt: Boolean, place: FieldInUse): FocusRequester {
    val focus = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current
    val currentPlace by rememberUpdatedState(place)
    LaunchedEffect(isAt) {
        // Without a keyboard in use, only text fields take the focus.
        if (isAt && inputMode.inputMode == InputMode.Keyboard && currentPlace.isOnPages()) focus.requestFocus()
    }
    return focus
}

/**
 * Marks a field's [area] in the color [mark]: [filled] softly, and [ringed] just outside its edge, as inside one it would
 * fill a small checkbox, which then looks checked.
 */
private fun DrawScope.drawField(area: IntRect, mark: Color, filled: Boolean, ringed: Boolean) {
    val topLeft = Offset(area.left.toFloat(), area.top.toFloat())
    val size = Size(area.width.toFloat(), area.height.toFloat())
    if (filled) drawRect(mark.copy(alpha = FIELD_FILL_ALPHA), topLeft, size)
    if (!ringed) return
    val width = FOCUS_RING.toPx()
    drawRect(mark, topLeft - Offset(width / 2, width / 2), Size(size.width + width, size.height + width), style = Stroke(width))
}

/**
 * The touch [areas] of fields [shown] where they are, kept apart: where two grown areas overlap while their fields do not,
 * the room between the fields is split in the middle, along the side they are furthest apart, so a tap goes to the
 * nearer field and each keeps its whole area for TalkBack.
 */
internal fun apart(shown: List<IntRect>, areas: List<IntRect>): List<IntRect> {
    val result = areas.toMutableList()
    for (i in result.indices) {
        for (j in i + 1 until result.size) {
            if (!result[i].overlaps(result[j]) || shown[i].overlaps(shown[j])) continue
            val (first, second) = split(shown[i], shown[j], result[i], result[j])
            result[i] = first
            result[j] = second
        }
    }
    return result
}

/** Touch areas [a] and [b] of fields [one] and [other], which do not overlap, cut apart in the middle of the gap. */
private fun split(one: IntRect, other: IntRect, a: IntRect, b: IntRect): Pair<IntRect, IntRect> {
    val across = max(other.left - one.right, one.left - other.right)
    val down = max(other.top - one.bottom, one.top - other.bottom)
    return if (across >= down) {
        if (one.right <= other.left) {
            val middle = (one.right + other.left) / 2
            a.copy(right = min(a.right, middle)) to b.copy(left = max(b.left, middle))
        } else {
            val middle = (other.right + one.left) / 2
            a.copy(left = max(a.left, middle)) to b.copy(right = min(b.right, middle))
        }
    } else if (one.bottom <= other.top) {
        val middle = (one.bottom + other.top) / 2
        a.copy(bottom = min(a.bottom, middle)) to b.copy(top = max(b.top, middle))
    } else {
        val middle = (other.bottom + one.top) / 2
        a.copy(top = max(a.top, middle)) to b.copy(bottom = min(b.bottom, middle))
    }
}

/** The role TalkBack gives a field of [kind]: text fields are edited, choices open their options, buttons are pressed. */
private fun roleOf(kind: FieldKind): Role? = when (kind) {
    FieldKind.Checkbox -> Role.Checkbox
    FieldKind.RadioButton -> Role.RadioButton
    FieldKind.ComboBox, FieldKind.ListBox -> Role.DropdownList
    FieldKind.Text -> null
    FieldKind.PushButton, FieldKind.Signature -> Role.Button
}

/** How long the same pages stay on screen before their fields are read, as their notes are. */
private const val FIELDS_SETTLED_MS = 100L

/** How strongly a fillable field is marked: enough to find it, not so much that its text is hard to read. */
private const val FIELD_FILL_ALPHA = 0.12f
private val FOCUS_RING = 2.dp
