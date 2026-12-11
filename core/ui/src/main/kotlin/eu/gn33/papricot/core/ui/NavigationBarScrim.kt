// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether Android draws its translucent scrim behind 3-button navigation, which the activity applies to its window.
 * It does by default (docs/design.md section 2); a screen that draws its own backdrop there turns it off while it is
 * shown, with [WithoutNavigationBarScrim].
 */
@Stable
class NavigationBarScrim {
    // A count, not a flag: during a transition, the screen leaving and the one coming can both be shown.
    private var screensWithBackdrop by mutableIntStateOf(0)

    /** Whether Android should draw the scrim now. */
    val isDrawn: Boolean
        get() = screensWithBackdrop == 0

    internal fun leaveOut() {
        screensWithBackdrop++
    }

    internal fun bringBack() {
        screensWithBackdrop--
    }
}

/** The activity's [NavigationBarScrim]; outside one (in tests of a single screen), one that nothing applies. */
val LocalNavigationBarScrim = staticCompositionLocalOf { NavigationBarScrim() }

/** Turns Android's navigation bar scrim off while this is composed, for a screen that draws its own backdrop there. */
@Composable
fun WithoutNavigationBarScrim() {
    val scrim = LocalNavigationBarScrim.current
    DisposableEffect(scrim) {
        scrim.leaveOut()
        onDispose { scrim.bringBack() }
    }
}
