// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember

/** The pages the camera shows, as they change. */
@Composable
internal fun rememberVisiblePages(state: DocumentCanvasState): State<List<Int>> = remember(state) {
    derivedStateOf {
        val layout = state.layout ?: return@derivedStateOf emptyList()
        val camera = state.camera
        layout.pagesIn(camera.visibleLeft(), camera.visibleTop(), camera.visibleRight(state.viewport), camera.visibleBottom(state.viewport))
    }
}
