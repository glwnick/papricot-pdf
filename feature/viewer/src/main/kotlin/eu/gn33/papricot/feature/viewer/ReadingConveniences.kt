// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.view.KeyEvent
import android.view.Surface
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import eu.gn33.papricot.core.settings.OrientationLock
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.feature.viewer.canvas.DocumentCanvasState

/**
 * Gives the volume keys to the viewer while it turns pages with them (ADR 0029). The activity offers it the keys that
 * nothing on screen used ([dispatch]), before the window changes the volume with them; nothing in the viewer uses the
 * volume keys, so they work whatever has focus, and not while a dialog, sheet or menu (windows of their own) is in
 * front. Main thread only.
 */
class VolumeKeys {
    /** Turns a page forward or back; null while the volume keys are the system's. */
    internal var turn: ((forward: Boolean) -> Unit)? = null

    /** Whether [event] was a volume key that turned a page (its key up too): if so, the volume is left as it was. */
    fun dispatch(event: KeyEvent): Boolean {
        val turn = turn ?: return false
        val forward = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> true
            KeyEvent.KEYCODE_VOLUME_UP -> false
            else -> return false
        }
        // Down turns, and repeats while the key is held.
        if (event.action == KeyEvent.ACTION_DOWN) turn(forward)
        return true
    }
}

/** The activity's [VolumeKeys]; one that no activity asks, unless the activity provides its own. */
val LocalVolumeKeys = staticCompositionLocalOf { VolumeKeys() }

/**
 * Applies the reader's [options] while a document is shown (ADR 0029): the volume keys turn pages of [canvas] as Page
 * Down and Page Up do, after [onTurn] (which hides the bars), the screen stays on, and its orientation is locked.
 */
@Composable
internal fun WhileReading(options: ReadingOptions, canvas: DocumentCanvasState, onTurn: () -> Unit) {
    VolumeKeysTurnPages(options.volumeKeysTurnPages) { forward ->
        onTurn()
        canvas.scrollByScreen(forward)
    }
    KeepScreenOn(options.keepScreenOn)
    LockOrientation(options.orientationLock)
}

/** While this is composed and [on], the volume keys [turn] pages: down forward, up back. */
@Composable
internal fun VolumeKeysTurnPages(on: Boolean, turn: (forward: Boolean) -> Unit) {
    val keys = LocalVolumeKeys.current
    val currentTurn by rememberUpdatedState(turn)
    DisposableEffect(keys, on) {
        if (on) keys.turn = { forward -> currentTurn(forward) }
        onDispose { keys.turn = null }
    }
}

/** While this is composed and [on], the screen stays on. */
@Composable
internal fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** While this is composed, the screen keeps [lock]'s orientation; then it follows the device again. */
@Composable
internal fun LockOrientation(lock: OrientationLock) {
    val activity = LocalActivity.current ?: return
    DisposableEffect(activity, lock) {
        activity.requestedOrientation = ScreenOrientation.requested(lock)
        onDispose {
            // A new activity takes over after a configuration change, with the lock still wanted: setting it free here
            // would turn the screen back, and the new one would turn it again.
            if (!activity.isChangingConfigurations) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

/** The orientations of the screen, apart from Android, for the orientation lock (ADR 0029). */
internal object ScreenOrientation {
    /** Android 16 lets large screens ignore the orientation an app asks for. */
    private const val IGNORED_FROM_SDK = 36
    private const val LARGE_SCREEN_DP = 600

    /**
     * Whether the screen can be locked now: not where Android ignores it, in a window that shares the screen
     * ([multiWindow]: split screen, a freeform window), whose shape is not how the device is held, and on large screens
     * from Android 16.
     */
    fun canLock(sdk: Int = Build.VERSION.SDK_INT, smallestWidthDp: Int, multiWindow: Boolean): Boolean =
        !multiWindow && (sdk < IGNORED_FROM_SDK || smallestWidthDp < LARGE_SCREEN_DP)

    /**
     * The lock that keeps the orientation the reader sees: [orientation] (`Configuration.ORIENTATION_*`) turned by
     * [rotation] (`Surface.ROTATION_*`) from the device's natural one. Turned by 180 or 270 degrees, it is the reverse
     * orientation, whether the device is naturally portrait (a phone) or landscape (some tablets).
     */
    fun lockFor(orientation: Int, rotation: Int): OrientationLock {
        val reverse = rotation == Surface.ROTATION_180 || rotation == Surface.ROTATION_270
        return if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            if (reverse) OrientationLock.ReverseLandscape else OrientationLock.Landscape
        } else {
            if (reverse) OrientationLock.ReversePortrait else OrientationLock.Portrait
        }
    }

    /** The orientation to ask Android for (`ActivityInfo.SCREEN_ORIENTATION_*`). */
    fun requested(lock: OrientationLock): Int = when (lock) {
        OrientationLock.Off -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        OrientationLock.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        OrientationLock.Landscape -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        OrientationLock.ReversePortrait -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        OrientationLock.ReverseLandscape -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
    }
}
