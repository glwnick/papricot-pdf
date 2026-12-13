// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.settings.OrientationLock
import eu.gn33.papricot.core.settings.ReadingOptions

/** Test tag of the reading options sheet. */
internal const val READING_OPTIONS_SHEET_TAG: String = "reading_options_sheet"

/**
 * The reader's [options] while a document is shown (ADR 0029): the volume keys turn pages, the screen stays on, and
 * its orientation is locked as the reader sees it now. Each change applies at once. Locking is missing where Android
 * would ignore it (large screens from Android 16).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReadingOptionsSheet(
    options: ReadingOptions,
    onChange: (change: (ReadingOptions) -> ReadingOptions) -> Unit,
    onDismiss: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val view = LocalView.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(READING_OPTIONS_SHEET_TAG),
        // Hidden until shown, then only fully open: no half-open stop.
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // The sheet reaches the bottom edge, and its content keeps clear of the navigation bar itself: with the default,
        // the sheet stops above the bar and leaves there a strip of its scrim, too small a target to tap.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.viewer_reading_options),
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 8.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            SwitchRow(R.string.viewer_options_volume_keys, checked = options.volumeKeysTurnPages) { on ->
                onChange { it.copy(volumeKeysTurnPages = on) }
            }
            SwitchRow(R.string.viewer_options_screen_on, checked = options.keepScreenOn) { on ->
                onChange { it.copy(keepScreenOn = on) }
            }
            // Read again as the configuration changes, which it does when the window starts or stops sharing the screen.
            val multiWindow = LocalActivity.current?.isInMultiWindowMode == true
            val canLock = ScreenOrientation.canLock(smallestWidthDp = configuration.smallestScreenWidthDp, multiWindow = multiWindow)
            val locked = options.orientationLock != OrientationLock.Off
            // A lock kept where it does not apply (a foldable opened, split screen) shows, so it can be turned off.
            if (canLock || locked) {
                SwitchRow(
                    R.string.viewer_options_lock_orientation,
                    checked = locked,
                    supporting = if (locked) stringResource(lockedIn(options.orientationLock, applies = canLock)) else null,
                ) { lock ->
                    val now = ScreenOrientation.lockFor(configuration.orientation, view.display?.rotation ?: 0)
                    onChange { it.copy(orientationLock = if (lock) now else OrientationLock.Off) }
                }
            }
        }
    }
}

/** What [lock] does, here where it [applies] or elsewhere. */
private fun lockedIn(lock: OrientationLock, applies: Boolean): Int {
    val landscape = lock == OrientationLock.Landscape || lock == OrientationLock.ReverseLandscape
    return when {
        applies && landscape -> R.string.viewer_options_locked_landscape
        applies -> R.string.viewer_options_locked_portrait
        landscape -> R.string.viewer_options_locked_landscape_elsewhere
        else -> R.string.viewer_options_locked_portrait_elsewhere
    }
}
