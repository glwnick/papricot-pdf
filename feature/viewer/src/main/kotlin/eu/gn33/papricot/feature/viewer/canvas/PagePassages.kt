// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setSelection
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.textSelectionRange
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Constraints
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.feature.viewer.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Whether an accessibility service is on, such as TalkBack, which reads the text of the pages: only then is it read for
 * them (ADR 0024).
 */
@Composable
internal fun rememberIsAccessibilityOn(): State<Boolean> {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    val isOn = remember(manager) { mutableStateOf(manager?.isEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener { isOn.value = it }
        manager?.addAccessibilityStateChangeListener(listener)
        isOn.value = manager?.isEnabled == true
        onDispose { manager?.removeAccessibilityStateChangeListener(listener) }
    }
    return isOn
}

/**
 * Calls [read] with the visible pages once the view is drawn and has stayed the same for a moment, so reading never competes
 * with rendering or costs a fling anything; a new view cancels the reading of the last one.
 */
internal suspend fun whenSettled(renderer: PageRenderer<*>, visiblePages: State<List<Int>>, read: suspend (pages: List<Int>) -> Unit) {
    snapshotFlow {
        renderer.generation
        if (renderer.isViewComplete) visiblePages.value else null
    }.collectLatest { pages ->
        if (pages == null) return@collectLatest
        delay(SETTLED_MS)
        read(pages)
    }
}

/** How long the same pages stay on screen before what is on them is read. */
private const val SETTLED_MS = 100L

/** The passages of the pages on screen, as they are read, for accessibility services (ADR 0024). */
@Stable
internal class PassagesOnScreen {
    val ofPages = mutableStateMapOf<Int, List<Passage>>()

    /**
     * Where TalkBack's cursor is in each passage, by page and passage, while nothing in it is selected: it moves the cursor
     * through the text by letter, word or line, and asks where it is.
     */
    val cursors = mutableStateMapOf<Pair<Int, Int>, Int>()

    /** Where in the reading order of [page] a link at [point] comes: after the passage it is in, or after them all. */
    fun traversalIndexOf(page: Int, point: Point): Float {
        val passages = ofPages[page].orEmpty()
        val index = passages.indexOfFirst { it.bounds.contains(point) }.takeIf { it >= 0 } ?: passages.lastIndex
        return index + AFTER
    }

    private companion object {
        const val AFTER = 0.5f
    }
}

/** Reads the passages of the pages on screen from [texts] once the view settles, while [isOn] (an accessibility service). */
@Composable
internal fun rememberPassages(
    texts: PageTextSource?,
    renderer: PageRenderer<*>,
    visiblePages: State<List<Int>>,
    isOn: State<Boolean>,
): PassagesOnScreen {
    val onScreen = remember(texts) { PassagesOnScreen() }
    LaunchedEffect(onScreen, renderer, isOn.value) {
        if (texts == null || !isOn.value) {
            onScreen.ofPages.clear()
            return@LaunchedEffect
        }
        whenSettled(renderer, visiblePages) { pages ->
            onScreen.ofPages.keys.retainAll(pages)
            onScreen.cursors.keys.retainAll { it.first in pages }
            for (page in pages) if (page !in onScreen.ofPages) onScreen.ofPages[page] = texts.textOf(page)?.passages().orEmpty()
        }
    }
    return onScreen
}

/**
 * The passages of [page], each where the page shows it ([geometry]), in the page's reading order: TalkBack reads them,
 * moves through them by letter, word and line, and selects in them with its own selection, which becomes the [selection].
 * They draw nothing and take no touch; with a tool that places something, [place] puts it in the middle of one.
 */
@Composable
internal fun PagePassages(
    page: Int,
    onScreen: PassagesOnScreen,
    selection: TextSelection?,
    place: CanvasPlace?,
    geometry: () -> PageGeometry,
) {
    val passages = onScreen.ofPages[page].orEmpty()
    if (passages.isEmpty()) return
    val areas by remember(
        passages,
        geometry
    ) { derivedStateOf { geometry().let { current -> passages.map { current.areaOf(it.bounds) } } } }
    Layout(
        content = { passages.forEachIndexed { index, passage -> PassageNode(page, index, passage, onScreen, selection, place) } },
        modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
        val placeables = measurables.zip(areas) { node, area -> node.measure(Constraints.fixed(area.width, area.height)) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            for ((node, area) in placeables.zip(areas)) if (!area.isEmpty) node.place(area.left, area.top)
        }
    }
}

@Composable
private fun PassageNode(
    page: Int,
    index: Int,
    passage: Passage,
    onScreen: PassagesOnScreen,
    selection: TextSelection?,
    place: CanvasPlace?,
) {
    val key = page to index
    val range = selection?.selected?.let { passage.selectedPart(page, it) } ?: TextRange(onScreen.cursors[key] ?: 0)
    val selectLabel = stringResource(R.string.viewer_selection_passage)
    Box(
        Modifier.semantics {
            text = AnnotatedString(passage.text)
            traversalIndex = index.toFloat()
            textSelectionRange = range
            if (place != null) {
                onClick(place.label) {
                    val bounds = passage.bounds
                    place.place(page, Point((bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2))
                    true
                }
            }
            if (selection != null) {
                setSelection { start, end, _ ->
                    onScreen.cursors[key] = end.coerceIn(0, passage.text.length)
                    when {
                        start != end -> selection.select(selectedText(page, passage, start, end))
                        // A move gives up the selection here, as in a text field: TalkBack moves on from what is reported.
                        selection.selected?.let { passage.selectedPart(page, it) } != null -> selection.select(null)
                    }
                    true
                }
                customActions = listOf(
                    CustomAccessibilityAction(selectLabel) {
                        selection.select(selectedText(page, passage, 0, passage.text.length))
                        true
                    },
                )
            }
        },
    )
}

/** The part of this passage of [page] that is [selected], null if none is. */
private fun Passage.selectedPart(page: Int, selected: SelectedText): TextRange? {
    val offsets = selected.on(page, end)
    val overlaps = !offsets.isEmpty() && offsets.last >= start
    return if (overlaps) TextRange(indexOf(offsets.first), indexOf(offsets.last + 1)) else null
}

private fun selectedText(page: Int, passage: Passage, start: Int, end: Int): SelectedText? = SelectedText.between(
    TextPlace(page, passage.pageOffset(minOf(start, end))),
    TextPlace(page, passage.pageOffset(maxOf(start, end))),
)
