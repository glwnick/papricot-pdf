// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.tappableElementIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import eu.gn33.papricot.core.ui.WithoutNavigationBarScrim
import eu.gn33.papricot.feature.viewer.canvas.InkLayer
import eu.gn33.papricot.feature.viewer.canvas.LocalInkLayer
import eu.gn33.papricot.feature.viewer.canvas.coversInk

/** Android's own bars, [shown] with the viewer's, over the document and a panel beside it alike; they cover what is drawn with [ink]. */
@Composable
internal fun AndroidBars(shown: Boolean, ink: InkLayer) {
    SystemBars(shown)
    CompositionLocalProvider(LocalInkLayer provides ink) { NavigationBarBackdrop(shown) }
}

/**
 * Shows or hides the status and navigation bars with the viewer's own bars. While hidden, a swipe from the edge shows
 * them for a moment, as Android does in other immersive apps; leaving the viewer shows them again.
 */
@Composable
internal fun SystemBars(shown: Boolean) {
    val view = LocalView.current
    val window = remember(view) { view.context.findActivity()?.window }
    if (window == null) return
    val controller = remember(window, view) { WindowInsetsControllerCompat(window, view) }
    DisposableEffect(controller) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
    }
    LaunchedEffect(controller, shown) {
        if (shown) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * Behind 3-button navigation, the top bar's surface with a hairline toward the document, coming and going with the
 * bars, in place of the translucent scrim Android would draw over the pages there (docs/design.md section 2). Gesture
 * navigation has no buttons to back, so nothing is drawn under it. The navigation bar is at the bottom, or at a side
 * of a phone held sideways, so the sides here are the screen's own, whatever the layout direction.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NavigationBarBackdrop(shown: Boolean) {
    WithoutNavigationBarScrim()
    val navigation = WindowInsets.navigationBarsIgnoringVisibility
    val buttons = WindowInsets.tappableElementIgnoringVisibility
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bottom = with(density) { minOf(navigation.getBottom(this), buttons.getBottom(this)).toDp() }
    val left = with(density) { minOf(navigation.getLeft(this, direction), buttons.getLeft(this, direction)).toDp() }
    val right = with(density) { minOf(navigation.getRight(this, direction), buttons.getRight(this, direction)).toDp() }
    val surface = Modifier.background(MaterialTheme.colorScheme.surfaceContainer)
    val hairline = MaterialTheme.colorScheme.outlineVariant
    val slide = tween<IntOffset>(BAR_ANIMATION_MS)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(Modifier.fillMaxSize()) {
            if (bottom > 0.dp) {
                AnimatedVisibility(
                    shown,
                    Modifier.align(Alignment.BottomCenter),
                    slideInVertically(slide) { it },
                    slideOutVertically(slide) { it }
                ) {
                    Column(Modifier.fillMaxWidth().coversInk()) {
                        HorizontalDivider(thickness = DividerDefaults.Thickness, color = hairline)
                        Box(surface.fillMaxWidth().height(bottom))
                    }
                }
            }
            if (left > 0.dp) {
                AnimatedVisibility(
                    shown,
                    Modifier.align(Alignment.CenterStart),
                    slideInHorizontally(slide) { -it },
                    slideOutHorizontally(slide) { -it }
                ) {
                    Row(Modifier.fillMaxHeight().coversInk()) {
                        Box(surface.fillMaxHeight().width(left))
                        VerticalDivider(thickness = DividerDefaults.Thickness, color = hairline)
                    }
                }
            }
            if (right > 0.dp) {
                AnimatedVisibility(
                    shown,
                    Modifier.align(Alignment.CenterEnd),
                    slideInHorizontally(slide) { it },
                    slideOutHorizontally(slide) { it }
                ) {
                    Row(Modifier.fillMaxHeight().coversInk()) {
                        VerticalDivider(thickness = DividerDefaults.Thickness, color = hairline)
                        Box(surface.fillMaxHeight().width(right))
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
