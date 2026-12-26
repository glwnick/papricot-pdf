// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.swipeUp

/** Swipes the pages up from just above the bar at the bottom of the canvas, which takes the touches on it. */
internal fun TouchInjectionScope.swipeUpThePage(durationMillis: Long = 200) =
    swipeUp(startY = height * ABOVE_BAR, durationMillis = durationMillis)

private const val ABOVE_BAR = 0.85f
