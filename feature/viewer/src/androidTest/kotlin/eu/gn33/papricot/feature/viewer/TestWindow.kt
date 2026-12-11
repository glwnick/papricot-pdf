// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.roundToIntSize
import androidx.compose.ui.unit.toSize

/**
 * Shows [content] as in a window of [width] by [height], so a phone emulator can stand in for a wider screen.
 *
 * When [exact], the content takes exactly that size from the screen's top start corner on, also beyond the screen, where
 * it is not touched and, for accessibility services, not there: the start of the bars, with the search field and its name,
 * stays on screen for the accessibility checks. Otherwise it only says that size and fills the screen it has.
 */
@Composable
internal fun TestWindow(width: Dp, height: Dp, exact: Boolean, content: @Composable () -> Unit) {
    val real = LocalWindowInfo.current
    val density = LocalDensity.current
    val window = object : WindowInfo by real {
        override val containerDpSize = DpSize(width, height)
        override val containerSize: IntSize = with(density) { containerDpSize.toSize().roundToIntSize() }
    }
    CompositionLocalProvider(LocalWindowInfo provides window) {
        if (exact) {
            Box(
                Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(width, height)
            ) { content() }
        } else {
            content()
        }
    }
}
