// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import android.os.Build
import android.view.MotionEvent
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed

// What pointer events say about drawing beyond Compose's own view of them (docs/adr/0040-ink.md).

/**
 * Whether [this] event takes back every pointer: Android's cancel, or the lift Compose makes of it, with no motion event
 * and its change of pressing already consumed.
 */
internal fun PointerEvent.cancels(): Boolean = when (val motion = motionEvent) {
    null -> changes.any { it.previousPressed && !it.pressed && it.isConsumed }
    else -> motion.actionMasked == MotionEvent.ACTION_CANCEL
}

/** Whether a pointer really went down in [this] event, rather than being given again after Compose took a gesture back. */
internal fun PointerEvent.isDown(): Boolean =
    motionEvent?.actionMasked.let { it == null || it == MotionEvent.ACTION_DOWN || it == MotionEvent.ACTION_POINTER_DOWN }

/** Whether Android marks [this] lift as a touch it found unintended, a palm (from Android 13; never before). */
internal fun MotionEvent.isCanceled(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && flags and MotionEvent.FLAG_CANCELED != 0

internal fun isStylusDown(change: PointerInputChange) = change.type == PointerType.Stylus && change.changedToDownIgnoreConsumed()
