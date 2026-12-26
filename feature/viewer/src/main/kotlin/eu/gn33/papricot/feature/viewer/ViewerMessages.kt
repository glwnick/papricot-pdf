// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.MessageHost
import eu.gn33.papricot.feature.viewer.canvas.coversInk

/**
 * Shows the viewer's [messages] at the bottom, clear of the navigation bar or, [aboveBar], of a bar there that keeps clear
 * of it itself, over the document if there is one; [cover] is what else covers the bottom.
 */
@Composable
internal fun BoxScope.ViewerMessages(messages: SnackbarHostState, aboveBar: Boolean = false, cover: Dp = 0.dp) {
    // Nothing is composed before the first message: nearly every document opens without one.
    var used by remember(messages) { mutableStateOf(false) }
    if (!used && messages.currentSnackbarData != null) used = true
    if (!used) return
    val sides = if (aboveBar) WindowInsetsSides.Horizontal else WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
    MessageHost(
        messages = messages,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(ViewerBars.insets.only(sides))
            .padding(bottom = cover)
            .coversInk(),
    )
}
