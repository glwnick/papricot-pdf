// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity

/**
 * Shows [messages] as snackbars. With large text the buttons go below the message, which beside them would be squeezed into a
 * tall column over the screen.
 */
@Composable
fun MessageHost(messages: SnackbarHostState, modifier: Modifier = Modifier) {
    val largeText = LocalDensity.current.fontScale >= LARGE_TEXT
    SnackbarHost(messages, modifier) { message ->
        Snackbar(message, actionOnNewLine = largeText && message.visuals.actionLabel != null)
    }
}

/** From here on a button takes about half a phone's width. */
private const val LARGE_TEXT = 1.5f
