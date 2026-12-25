// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import eu.gn33.papricot.feature.viewer.canvas.coversInk

/** Shows the viewer's [messages] at the bottom, clear of the navigation bar, over the document if there is one. */
@Composable
internal fun BoxScope.ViewerMessages(messages: SnackbarHostState) {
    // Nothing is composed before the first message: nearly every document opens without one.
    var used by remember(messages) { mutableStateOf(false) }
    if (!used && messages.currentSnackbarData != null) used = true
    if (!used) return
    SnackbarHost(
        hostState = messages,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(ViewerBars.insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .coversInk(),
    )
}
