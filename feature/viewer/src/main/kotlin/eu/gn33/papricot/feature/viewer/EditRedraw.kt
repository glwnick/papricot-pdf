// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Renders again what an edit, undo or redo changed ([PageRenderer.redraw]), named in system traces from the engine's
 * result until the pages on screen have their new images, which the next frame draws ([TRACE_EDIT_REDRAWN]); the undo
 * benchmark holds it to one frame. Called on the main thread; [scope] runs there.
 */
internal fun PageRenderer<*>.redrawTraced(result: EditResult, scope: CoroutineScope, trace: TraceSections) {
    val cookie = trace.begin(TRACE_EDIT_REDRAWN)
    redraw(result.changes)
    scope.launch {
        try {
            awaitViewReady()
        } finally {
            // Also when the viewer is left first.
            trace.end(TRACE_EDIT_REDRAWN, cookie)
        }
    }
}

/** Trace section from an edit's result to the new images of the pages on screen (docs/adr/0048-editing-performance.md). */
internal const val TRACE_EDIT_REDRAWN = "Papricot.editRedrawn"
