// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState
import eu.gn33.papricot.feature.viewer.canvas.selectionOnScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/**
 * Android's own menu for selected text, beside it: copy, share, select all, and what the reader's other apps offer. It is there
 * while the selection can be seen and rests; it goes while the reader changes it or moves the document. [modifier] is the
 * canvas's, so this is in the same place.
 */
@Composable
internal fun SelectionMenu(mode: SelectionMode, canvas: DocumentCanvasState, modifier: Modifier) {
    val view = LocalView.current
    val room = with(LocalDensity.current) { HANDLE_ROOM.roundToPx() }
    val menu = remember(mode, view) { FloatingMenu(view, mode) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() })
    LaunchedEffect(menu, canvas, room) {
        snapshotFlow { mode.isActive }.collectLatest { isActive ->
            menu.hide()
            if (!isActive) return@collectLatest
            // Their names come from the apps themselves, which takes a while if there are many.
            val apps = async(Dispatchers.IO) { mode.context.textApps() }
            snapshotFlow { if (mode.selection.isDragging) null else canvas.selectionOnScreen(mode.selection)?.let { it to mode.isAll } }
                .collectLatest { shown ->
                    menu.hide()
                    if (shown == null) return@collectLatest
                    delay(SETTLED_MS)
                    val area = shown.first.run { Rect(left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt() + room) }
                    area.offset(origin.x.roundToInt(), origin.y.roundToInt())
                    menu.show(area, apps.await())
                }
        }
    }
    DisposableEffect(menu) { onDispose(menu::hide) }
}

private class FloatingMenu(private val view: View, private val mode: SelectionMode) {
    private var shown: ActionMode? = null

    /** Beside [area] of the view, with [apps] after what the app itself does. */
    fun show(area: Rect, apps: List<TextApp>) {
        shown = view.startActionMode(MenuCallback(mode, area, apps) { shown = null }, ActionMode.TYPE_FLOATING)
    }

    fun hide() {
        shown?.finish()
        shown = null
    }
}

private class MenuCallback(
    private val mode: SelectionMode,
    private val area: Rect,
    private val apps: List<TextApp>,
    private val onGone: () -> Unit,
) : ActionMode.Callback2() {
    private val actions = mutableMapOf<Int, () -> Unit>()

    override fun onCreateActionMode(actionMode: ActionMode, menu: Menu): Boolean {
        // Android's names for what it has in every other text.
        menu.add(android.R.string.copy, mode::copy)
        menu.add(R.string.viewer_selection_share, mode::share)
        if (!mode.isAll) menu.add(android.R.string.selectAll, mode::selectAll)
        for (app in apps) menu.add(app.label) { mode.send(app) }
        return true
    }

    private fun Menu.add(@StringRes title: Int, action: () -> Unit) = add(mode.context.getString(title), action)

    private fun Menu.add(title: String, action: () -> Unit) {
        val id = actions.size + 1
        actions[id] = action
        add(Menu.NONE, id, id, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
    }

    override fun onPrepareActionMode(actionMode: ActionMode, menu: Menu): Boolean = false

    override fun onActionItemClicked(actionMode: ActionMode, item: MenuItem): Boolean {
        val action = actions[item.itemId] ?: return false
        action()
        return true
    }

    override fun onDestroyActionMode(actionMode: ActionMode) = onGone()

    override fun onGetContentRect(actionMode: ActionMode, view: View, outRect: Rect) = outRect.set(area)
}

private const val SETTLED_MS = 150L

/** Below the selected text, for its handles. */
private val HANDLE_ROOM = 24.dp
